package org.uci.proxy.connection

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.uci.proxy.common.stateInUi
import org.uci.proxy.core.log.LogBuffer
import org.uci.proxy.core.model.LogEntry
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.model.RuleKind
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.port.ActiveProfileStore
import org.uci.proxy.core.port.LocalNetworkPermission
import org.uci.proxy.core.port.ProfileRepository
import org.uci.proxy.core.port.TunnelMonitor
import org.uci.proxy.core.proxy.ProxyTestResult
import org.uci.proxy.core.proxy.ProxyTester
import org.uci.proxy.core.quota.QuotaStatus
import org.uci.proxy.core.quota.QuotaTracker
import org.uci.proxy.core.traffic.LiveTraffic
import org.uci.proxy.core.traffic.TrafficMonitor
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.measureTimedValue

/** El resultado de probar el proxy del perfil activo desde «Conexión». */
sealed interface ProxyCheck {
    data object Idle : ProxyCheck

    data object Running : ProxyCheck

    data object LocalNetworkDenied : ProxyCheck

    /** [millis] es lo que tardó la prueba completa: conectar, autenticarse y abrir el túnel de prueba. */
    data class Finished(val result: ProxyTestResult, val millis: Long) : ProxyCheck
}

/**
 * Cómo sale el tráfico del perfil, contado para un resumen de una línea.
 * @param rules cuántas reglas hay de cada tipo para cada salida.
 */
data class RoutingSummary(
    val enabled: Boolean,
    val defaultExit: RouteExit,
    val hasVpn: Boolean,
    val rules: Map<RouteExit, Map<RuleKind, Int>> = emptyMap(),
)

fun ProxyProfile.routingSummary(): RoutingSummary = RoutingSummary(
    enabled = routing.enabled,
    defaultExit = if (routing.enabled) {
        routing.defaultExit
    } else if (countryExit != null) {
        RouteExit.VPN
    } else {
        RouteExit.PROXY
    },
    hasVpn = countryExit != null,
    rules = if (!routing.enabled) {
        emptyMap()
    } else {
        routing.rules.groupBy { it.exit }.mapValues { (_, rules) -> rules.groupingBy { it.kind }.eachCount() }
    },
)

data class ConnectionUiState(
    /** False donde el túnel aún no existe (iOS): no se ofrece conectar. */
    val tunnelAvailable: Boolean = true,
    val profiles: List<ProxyProfile> = emptyList(),
    val activeProfile: ProxyProfile? = null,
    val tunnel: TunnelState = TunnelState.Disconnected,
    /**
     * Desde cuándo está conectado, o null si no se sabe: solo se cuenta cuando esta pantalla vio la conexión
     * completarse (si la app se abre con el túnel ya conectado, no se inventa una hora).
     */
    val connectedSince: TimeMark? = null,
    val check: ProxyCheck = ProxyCheck.Idle,
    /** Los últimos mensajes importantes del registro, el más reciente primero. */
    val recentActivity: List<LogEntry> = emptyList(),
    /** El tráfico de la sesión en curso, medido en el motor. */
    val traffic: LiveTraffic = LiveTraffic(),
    /** La cuota de la UCI del perfil activo, si la consulta. */
    val quota: QuotaStatus = QuotaStatus(),
) {
    /** Con el túnel ocupado con un perfil no se cambia de perfil: primero hay que desconectar. */
    val canChangeProfile: Boolean
        get() = TunnelShortcuts.canChangeProfile(tunnel)

    /** Cómo sale el tráfico del perfil activo; se cuenta una vez por estado, no en cada lectura. */
    val routing: RoutingSummary? = activeProfile?.routingSummary()
}

/**
 * La pantalla principal: el perfil activo, el botón de conectar, la prueba del proxy, cómo sale el tráfico y la
 * actividad reciente y, con el túnel activo, el tráfico en vivo. Solo muestra datos reales, medidos en el motor.
 */
class ConnectionViewModel(
    private val profiles: ProfileRepository,
    private val activeProfileStore: ActiveProfileStore,
    /** Conectar y elegir perfil, con las mismas reglas que el menú y el icono del escritorio. */
    private val shortcuts: TunnelShortcuts,
    private val monitor: TunnelMonitor,
    private val proxyTester: ProxyTester,
    private val localNetworkPermission: LocalNetworkPermission,
    private val logBuffer: LogBuffer,
    private val timeSource: TimeSource,
    private val traffic: TrafficMonitor,
    private val quota: QuotaTracker = QuotaTracker.None,
) : ViewModel() {
    private val check = MutableStateFlow<ProxyCheck>(ProxyCheck.Idle)
    private val connectedSince = MutableStateFlow<TimeMark?>(null)

    init {
        // Se cuenta el tiempo conectado solo si se vio pasar de «conectando» a «conectado».
        var previous: TunnelState = monitor.state.value
        monitor.state.onEach { state ->
            when {
                state is TunnelState.Connected && previous is TunnelState.Connecting -> connectedSince.value = timeSource.markNow()
                state !is TunnelState.Connected -> connectedSince.value = null
            }
            previous = state
        }.launchIn(viewModelScope)
    }

    /** Ver [stateInUi]: las acciones no leen de aquí, sino de las fuentes. */
    val uiState: StateFlow<ConnectionUiState> = combine(
        profiles.profiles,
        activeProfileStore.activeProfileId,
        monitor.state,
        combine(check, connectedSince, ::Pair),
        // La actividad reciente se filtra cuando cambia el registro, no con cada lectura del tráfico.
        combine(logBuffer.entries.map(::recentActivity), traffic.live, quota.status, ::Triple),
    ) { list, chosen, tunnel, (check, since), (recent, live, quotaStatus) ->
        buildState(list, chosen, tunnel, check, since, recent, live, quotaStatus)
    }.stateInUi(
        viewModelScope,
        buildState(
            profiles.profiles.value,
            activeProfileStore.activeProfileId.value,
            monitor.state.value,
            check.value,
            connectedSince.value,
            recentActivity(logBuffer.entries.value),
            traffic.live.value,
            quota.status.value,
        ),
    )

    private fun buildState(
        list: List<ProxyProfile>,
        chosen: String?,
        tunnel: TunnelState,
        check: ProxyCheck,
        since: TimeMark?,
        recent: List<LogEntry>,
        live: LiveTraffic,
        quotaStatus: QuotaStatus,
    ) = ConnectionUiState(
        tunnelAvailable = shortcuts.isAvailable,
        profiles = list,
        activeProfile = activeProfile(list, chosen, tunnel),
        tunnel = tunnel,
        connectedSince = since,
        check = check,
        recentActivity = recent,
        traffic = live,
        quota = quotaStatus,
    )

    private fun recentActivity(log: List<LogEntry>): List<LogEntry> =
        log.asReversed().asSequence().filter { it.level >= LogLevel.INFO }.take(RECENT_ACTIVITY).toList()

    private fun activeProfile(list: List<ProxyProfile>, chosen: String?, tunnel: TunnelState): ProxyProfile? {
        val activeId = TunnelShortcuts.activeProfileId(list, chosen, tunnel)
        return list.firstOrNull { it.id == activeId }
    }

    /** El perfil activo según las fuentes, para las acciones (no depende de que la pantalla esté mirando). */
    private fun currentActiveProfile(): ProxyProfile? {
        val activeId = shortcuts.activeProfileId()
        return profiles.profiles.value.firstOrNull { it.id == activeId }
    }

    fun selectProfile(id: String) {
        // El resultado anterior era de otro perfil.
        if (shortcuts.selectProfile(id)) check.value = ProxyCheck.Idle
    }

    fun connect() {
        viewModelScope.launch { shortcuts.connect() }
    }

    fun disconnect() {
        viewModelScope.launch { shortcuts.disconnect() }
    }

    fun testProxy() {
        val profile = currentActiveProfile() ?: return
        if (check.value == ProxyCheck.Running) return
        check.value = ProxyCheck.Running
        viewModelScope.launch {
            val outcome = if (!localNetworkPermission.request()) {
                ProxyCheck.LocalNetworkDenied
            } else {
                val password = profiles.password(profile.id)
                val (result, took) = timeSource.measureTimedValue { proxyTester.test(profile, password) }
                ProxyCheck.Finished(result, took.inWholeMilliseconds)
            }
            // Si mientras tanto se eligió otro perfil, este resultado ya no le corresponde.
            check.update { if (it == ProxyCheck.Running && currentActiveProfile()?.id == profile.id) outcome else it }
        }
    }

    private companion object {
        const val RECENT_ACTIVITY = 4
    }
}
