package org.uci.proxy.core.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.dns.LocalDnsPolicy
import org.uci.proxy.core.dns.LocalDnsResolver
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.LocalDnsConfig
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.model.RoutingRules
import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.model.code
import org.uci.proxy.core.packet.Ipv4Route
import org.uci.proxy.core.packet.routesExcluding
import org.uci.proxy.core.port.DnsTransport
import org.uci.proxy.core.port.EngineStateDirectories
import org.uci.proxy.core.port.HostResolver
import org.uci.proxy.core.port.LocalAddresses
import org.uci.proxy.core.port.LocalDnsSource
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.PlatformTunnel
import org.uci.proxy.core.port.ProfileRepository
import org.uci.proxy.core.port.TunConfig
import org.uci.proxy.core.port.TunnelUnavailableException
import org.uci.proxy.core.proxy.ProxyTester
import org.uci.proxy.core.routing.RuleSet
import org.uci.proxy.core.traffic.TrafficMeter
import org.uci.proxy.core.traffic.TrafficStore
import org.uci.proxy.core.vpn.CountryEngines
import org.uci.proxy.core.vpn.CountryExitStart
import org.uci.proxy.core.vpn.ExitContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Ejecuta un túnel de principio a fin: elige direcciones, crea la interfaz, corre el motor
 * y va publicando el estado.
 *
 * @param publicRoutes destinos de Internet que entran en el túnel. Por defecto, todo el IPv4 público:
 *   las redes privadas quedan fuera para que la red local y el propio proxy se alcancen directamente.
 *   Visible en el módulo para que las pruebas comprueben el grafo, como [traffic].
 */
class TunnelRunner(
    private val profiles: ProfileRepository,
    private val addressPlanner: TunAddressPlanner,
    private val engineFactory: TunnelEngineFactory,
    private val hostResolver: HostResolver,
    private val stateStore: TunnelStateStore,
    private val dispatchers: AppDispatchers,
    private val logger: Logger,
    internal val publicRoutes: PublicRoutes = PublicRoutes.All,
    /** Los motores de «Otro País» de esta plataforma. Sin ninguno, esos perfiles no conectan. */
    private val engines: CountryEngines = CountryEngines.None,
    /** Dónde guarda cada perfil el estado de su motor (la identidad de un nodo de Tailscale). */
    private val stateDirectories: EngineStateDirectories = EngineStateDirectories.None,
    /** El DNS de la red real, para abrir sin proxy lo interno. Sin él, todo va como siempre. */
    private val localDnsSource: LocalDnsSource = LocalDnsSource.None,
    /**
     * Cómo se consulta ese DNS. Va siempre con [localDnsSource]: con [DnsTransport.None] y un DNS local, las consultas a
     * los nombres internos no tendrían respuesta. Producción inyecta los dos; las pruebas que no lo usan, ninguno.
     */
    private val dnsTransport: DnsTransport = DnsTransport.None,
    /** Donde se publica cada segundo el tráfico que pasó. */
    internal val traffic: TrafficStore = TrafficStore(),
    private val timeSource: TimeSource = TimeSource.Monotonic,
    /**
     * Prueba el proxy antes de levantar el túnel, para no decir «Conectado» con la contraseña mal o el proxy caído.
     * Null: no se prueba (un probador que dijera siempre «funciona» dejaría en el registro una prueba que no se hizo).
     */
    private val proxyProbe: ProxyTester? = null,
    /**
     * Las direcciones del equipo, para distinguir «sin red» de «el nombre del proxy no existe». Null: se supone que hay red
     * (una lista vacía querría decir lo contrario, así que no hay un valor neutro).
     */
    private val localAddresses: LocalAddresses? = null,
) {
    /** Carga el perfil y su contraseña del almacén y ejecuta el túnel. */
    suspend fun run(platformTunnel: PlatformTunnel, profileId: String, settings: AppSettings = AppSettings()) {
        val profile = profiles.profiles.value.firstOrNull { it.id == profileId }
        if (profile == null) {
            fail(TunnelFailure.ProfileNotFound)
            return
        }
        val exit = profile.countryExit
        val start = if (exit == null) null else profiles.exitSecrets(profileId)?.let { CountryExitStart(exit, it, stateDirectories.forProfile(profileId)) }
        if (exit != null && start == null) {
            logger.log(LogLevel.ERROR, TAG, "El perfil sale por Otro País pero no se pudieron leer sus secretos")
            fail(TunnelFailure.VpnSecretsMissing)
            return
        }
        run(platformTunnel, profile, profiles.password(profileId), settings, start)
    }

    /**
     * Suspende mientras el túnel esté activo. Termina cuando la interfaz se cierra o al cancelar,
     * y en ambos casos deja el estado en desconectado (o en fallo, si no llegó a arrancar).
     */
    suspend fun run(
        platformTunnel: PlatformTunnel,
        profile: ProxyProfile,
        password: String,
        settings: AppSettings = AppSettings(),
        /** Si no es null, el tráfico sale por «Otro País» con este motor en vez de por el proxy directamente. */
        vpn: CountryExitStart? = null,
    ) {
        // Antes de tocar la red: con el túnel activo el DNS del equipo ya no devuelve direcciones reales.
        val proxyAddress = hostResolver.resolveIpv4(profile.host)
        if (proxyAddress == null) {
            logger.log(LogLevel.ERROR, TAG, "No se pudo resolver el proxy ${profile.host}")
            fail(if (hasNetwork()) TunnelFailure.ProxyHostUnresolved(profile.host) else TunnelFailure.NoNetwork)
            return
        }
        val resolvedProfile = profile.copy(host = proxyAddress)
        checkProxy(resolvedProfile, password)?.let {
            fail(it)
            return
        }
        // Todo por Otro País y sin reglas es un reparto con la VPN por defecto: así su caída se trata igual que con reglas
        // (por el proxy o bloqueado, según el ajuste) y hay un solo camino.
        val allThroughVpn = vpn != null && !profile.routing.enabled
        val routing = if (allThroughVpn) RoutingRules(enabled = true, defaultExit = RouteExit.VPN) else profile.routing
        // También antes de tocar la red: el DNS de la red real deja de verse en cuanto el túnel captura el DNS.
        val localDnsConfig = readLocalDns()

        // Con reglas de salida que usan «Otro País», la VPN se abre antes que la interfaz: así las primeras consultas DNS
        // ya pueden ir por ella. Si no conecta, el túnel arranca igual y lo suyo sale por el proxy mientras se reintenta.
        val rules = if (routing.enabled) RuleSet(routing) else null
        val vpnStart = if (routing.usesVpn) vpn else null
        if (routing.usesVpn && vpnStart == null) {
            logger.log(LogLevel.WARN, TAG, "Las reglas mandan tráfico por Otro País, pero el perfil no tiene VPN: sale por el proxy")
        }
        val vpnSupervisor = vpnStart?.let { VpnSupervisor(engines, ExitContext(resolvedProfile, password, settings), it, stateStore, logger) }
        val firstAttempt = vpnSupervisor?.open()
        val firstSession = firstAttempt?.session
        // Sin reglas, una VPN que no puede conectar nunca (credenciales, archivo, motor) es un fallo, como siempre: con
        // todo por ella, arrancar sin ella sería sacarlo todo por el proxy o bloquearlo todo sin remedio.
        val permanentFailure = firstAttempt?.failure?.takeIf { !firstAttempt.retry }
        if (allThroughVpn && permanentFailure != null) {
            fail(permanentFailure)
            return
        }
        // La red de la VPN (la de Tailscale, por ejemplo) también entra en la interfaz, y el MTU no puede pasar del suyo.
        val vpnNetwork = if (allThroughVpn) firstSession?.network else null

        val plan = addressPlanner.plan()
        val directRoutes = rules?.directRoutes.orEmpty()
        val tun = try {
            platformTunnel.establish(
                TunConfig(
                    sessionName = profile.name,
                    address = plan.tunAddressText,
                    dnsServer = plan.dnsServerText,
                    mtu = minOf(MTU, vpnNetwork?.mtu ?: MTU),
                    // Los rangos con salida directa no entran en la interfaz: el sistema los manda por la red real.
                    routes = listOf(plan.subnet) + listOfNotNull(vpnNetwork?.subnet) +
                        if (directRoutes.isEmpty()) publicRoutes.routes else routesExcluding(directRoutes, from = publicRoutes.routes),
                    proxyAddress = proxyAddress,
                    excludedApps = rules?.directApps.orEmpty(),
                ),
            )
        } catch (e: TunnelUnavailableException) {
            logger.log(LogLevel.ERROR, TAG, "No se pudo crear la interfaz: ${e.message}")
            firstSession?.close()
            fail(TunnelFailure.InterfaceUnavailable)
            return
        }

        val meter = TrafficMeter()
        val link = VpnLink(
            plan.tunAddress,
            logger,
            onViaProxy = { host -> noteViaProxy(host) },
            meter = meter,
            fallbackToProxy = settings.vpnFallbackToProxy,
            timeSource = timeSource,
        )
        val split = rules?.let { SplitRouting(it, link) }
        val localDns = localDnsFor(localDnsConfig, settings, rules, reserved = listOf(plan.subnet))
        logger.log(LogLevel.INFO, TAG, "Túnel activo en ${plan.tunAddressText}, proxy $proxyAddress" + if (rules != null) ", con reglas de salida" else "")
        val vpnDown = vpnSupervisor != null && firstSession == null
        if (vpnDown) logger.log(LogLevel.WARN, TAG, "Otro País no conectó: lo que iba por él ${whileVpnDown(settings)}")
        traffic.reset()
        stateStore.set(TunnelState.Connected(profile.id, vpnDown = vpnDown, vpnBlocked = vpnDown && !settings.vpnFallbackToProxy))
        try {
            coroutineScope {
                // En este ámbito viven también el temporizador TCP y los relés de cada conexión.
                val health = ProxyHealth(timeSource)
                val engine = engineFactory.create(
                    plan, output = tun, scope = this, profile = resolvedProfile, password = password, settings = settings,
                    split = split, localDns = localDns, meter = meter, health = health,
                )
                val loop = launch(dispatchers.background) { engine.run(tun) }
                launch { sampleTraffic(meter) }
                launch { watchProxy(health) }
                if (vpnSupervisor != null && firstAttempt != null) {
                    launch { vpnSupervisor.supervise(firstAttempt, link, tun, profile.id) }
                }
                try {
                    loop.join()
                } catch (e: CancellationException) {
                    // La lectura de la interfaz es bloqueante y no atiende a la cancelación:
                    // solo cerrar la interfaz la despierta.
                    tun.close()
                    link.closeSession()
                    throw e
                }
                // La interfaz se cerró sola: se detiene lo que quede en marcha para que el ámbito termine.
                coroutineContext.cancelChildren()
            }
        } finally {
            tun.close()
            link.closeSession()
            stateStore.set(TunnelState.Disconnected)
            logger.log(LogLevel.INFO, TAG, "Túnel detenido")
        }
    }

    /** Pone el estado en fallo y lo deja en el registro con su código, el mismo que muestra la interfaz. */
    private fun fail(failure: TunnelFailure) {
        logger.log(LogLevel.ERROR, TAG, "No se pudo conectar [${failure.code}]: $failure")
        stateStore.set(TunnelState.Failed(failure))
    }

    /** Sin ninguna dirección que no sea de bucle local ni autoasignada, el equipo no tiene red. */
    private fun hasNetwork(): Boolean {
        val addresses = localAddresses?.ipv4() ?: return true
        return addresses.any { address -> !LOOPBACK.contains(address) && !LINK_LOCAL.contains(address) }
    }

    /** Prueba el proxy antes de levantar el túnel; devuelve lo que impide conectar, o null. */
    private suspend fun checkProxy(profile: ProxyProfile, password: String): TunnelFailure? {
        val probe = proxyProbe ?: return null
        val result = probe.test(profile, password)
        logger.log(LogLevel.DEBUG, TAG, "Prueba del proxy antes de conectar: $result")
        return result.blockingFailure()
    }

    /** Mientras el túnel está en pie, lleva al estado lo que le pase al proxy, para que la interfaz avise. */
    private suspend fun watchProxy(health: ProxyHealth) {
        while (true) {
            delay(TRAFFIC_INTERVAL)
            val problem = health.problem
            stateStore.update { state ->
                if (state is TunnelState.Connected && state.proxyProblem != problem) {
                    if (problem != null) logger.log(LogLevel.WARN, TAG, "El proxy está fallando con el túnel conectado: $problem")
                    state.copy(proxyProblem = problem)
                } else {
                    state
                }
            }
        }
    }

    /** Apunta que [host] sale por el proxy en vez de por Otro País, para que la interfaz lo diga. */
    private fun noteViaProxy(host: String) = stateStore.update { state ->
        if (state !is TunnelState.Connected || state.vpnDown) return@update state
        state.copy(viaProxy = (state.viaProxy - host + host).takeLast(MAX_VIA_PROXY))
    }

    /**
     * Publica cada segundo lo que contó [meter], hasta que se cancela; entonces publica lo que quedaba, para no perder el
     * último trozo de la sesión.
     */
    private suspend fun sampleTraffic(meter: TrafficMeter) {
        var last = timeSource.markNow()
        try {
            while (true) {
                delay(TRAFFIC_INTERVAL)
                val elapsed = last.elapsedNow()
                last = timeSource.markNow()
                traffic.record(meter.drain(elapsed.inWholeMilliseconds))
            }
        } finally {
            withContext(NonCancellable) { traffic.record(meter.drain(last.elapsedNow().inWholeMilliseconds)) }
        }
    }

    private suspend fun readLocalDns(): LocalDnsConfig {
        val config = try {
            localDnsSource.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.log(LogLevel.WARN, TAG, "No se pudo leer el DNS de la red: ${e.message}")
            LocalDnsConfig.NONE
        }
        if (config.servers.isNotEmpty()) {
            logger.log(
                LogLevel.DEBUG,
                TAG,
                "DNS de la red: ${config.servers.joinToString()}" +
                    if (config.searchDomains.isEmpty()) "" else "; dominios ${config.searchDomains.joinToString()}",
            )
        }
        return config
    }

    /** El DNS de la red local para esta sesión, o null si no hay nada que atender con él. */
    private fun localDnsFor(config: LocalDnsConfig, settings: AppSettings, rules: RuleSet?, reserved: List<Ipv4Route>): LocalDns? {
        val resolver = LocalDnsResolver(config.servers, dnsTransport, reserved, logger)
        if (resolver.servers.isEmpty()) {
            if (config.servers.isNotEmpty()) logger.log(LogLevel.DEBUG, TAG, "El DNS de la red no es interno: la red local va como siempre")
            return null
        }
        val policy = LocalDnsPolicy(config.searchDomains, settings.intranetDirect, rules)
        if (settings.intranetDirect && config.searchDomains.isNotEmpty()) {
            logger.log(LogLevel.INFO, TAG, "Red local sin proxy: ${config.searchDomains.joinToString()}")
        }
        return LocalDns(policy, resolver)
    }

    private companion object {
        const val TAG = "Tunnel"
        val LOOPBACK = Ipv4Route.parse("127.0.0.0/8")
        val LINK_LOCAL = Ipv4Route.parse("169.254.0.0/16")
        const val MTU = 1500

        // Cuántos nombres que salen por el proxy en vez de por Otro País se recuerdan para mostrarlos.
        const val MAX_VIA_PROXY = 20

        val TRAFFIC_INTERVAL = 1.seconds
    }
}
