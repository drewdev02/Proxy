package org.uci.proxy.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.uci.proxy.common.catchingFailures
import org.uci.proxy.common.classifyStorageError
import org.uci.proxy.common.exitSearchReason
import org.uci.proxy.core.common.IdGenerator
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.CountryEngineKind
import org.uci.proxy.core.model.CountryExitSecrets
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.model.RoutingRules
import org.uci.proxy.core.port.LocalNetworkPermission
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.ProfileRepository
import org.uci.proxy.core.port.SettingsRepository
import org.uci.proxy.core.profile.ProfileDraft
import org.uci.proxy.core.profile.ProfileField
import org.uci.proxy.core.profile.ProfileValidation
import org.uci.proxy.core.profile.ProfileValidator
import org.uci.proxy.core.proxy.ProxyTester
import org.uci.proxy.core.vpn.CountryEngineCatalog
import org.uci.proxy.core.vpn.tailscale.ExitNodeListing
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res

class ProfileEditorViewModel(
    private val repository: ProfileRepository,
    private val validator: ProfileValidator,
    private val idGenerator: IdGenerator,
    private val proxyTester: ProxyTester,
    private val localNetworkPermission: LocalNetworkPermission,
    private val logger: Logger,
    /** Qué motores de Otro País hay, y la búsqueda de nodos de Tailscale. */
    private val catalog: CountryEngineCatalog = CountryEngineCatalog.OpenVpnOnly,
    /** Los ajustes con los que se busca: cómo pedirle al proxy las IP públicas. */
    private val settings: SettingsRepository? = null,
    /** De dónde se puede obtener un `.ovpn`; null: solo a mano. */
    private val ovpnImporter: OvpnImporter? = null,
) : ViewModel() {
    private val state = MutableStateFlow(ProfileEditorUiState())
    val uiState: StateFlow<ProfileEditorUiState> = state.asStateFlow()

    private var editingId: String? = null

    /** Para qué perfil se preparó el formulario (null dentro de [Started] es «perfil nuevo»); null si aún no se preparó. */
    private var started: Started? = null

    private data class Started(val profileId: String?)

    /** Lo que se está pidiendo a un proveedor de `.ovpn`. */
    private var ovpnJob: Job? = null

    /**
     * Prepara el formulario: vacío si [profileId] es null, o con los datos del perfil a editar.
     *
     * Pedir lo mismo otra vez no hace nada. La pantalla lo pide al aparecer, y vuelve a aparecer cuando el sistema recrea
     * la actividad (al rotar el móvil, por ejemplo) mientras este view model sigue vivo con lo que el usuario escribió.
     */
    fun start(profileId: String?) {
        if (started == Started(profileId)) return
        started = Started(profileId)
        ovpnJob?.cancel()
        ovpnImporter?.forget()
        val existing = profileId?.let { id -> repository.profiles.value.firstOrNull { it.id == id } }
        editingId = existing?.id
        val engines = catalog.available.ifEmpty { listOf(CountryEngineKind.OPENVPN) }
        state.value = ProfileEditorUiState(
            isNew = existing == null,
            draft = existing?.toDraft() ?: ProfileDraft(),
            vpn = existing?.countryExit?.let(VpnDraft::from) ?: VpnDraft(engine = engines.first()),
            routing = RoutingDraft(
                rules = existing?.routing ?: RoutingRules(),
                // Una regla nueva va por Otro País solo si el perfil lo tiene; si no, esa salida no se puede elegir.
                newRuleExit = if (existing?.countryExit != null) RouteExit.VPN else RouteExit.PROXY,
            ),
            engines = engines,
            uciQuota = existing?.uciQuota,
            ovpnSources = ovpnImporter?.sources.orEmpty(),
        )
        if (existing != null) {
            viewModelScope.launch {
                val password = guarded("leer la contraseña") { repository.password(existing.id) }.orEmpty()
                val secrets = if (existing.countryExit != null) guarded("leer los secretos de Otro País") { repository.exitSecrets(existing.id) } else null
                // Si entretanto se abrió otro perfil, estos datos ya no corresponden al formulario.
                if (editingId == existing.id) {
                    state.update {
                        it.copy(
                            password = password,
                            vpn = it.vpn.withSecrets(secrets),
                        )
                    }
                }
            }
        }
    }

    fun updateDraft(draft: ProfileDraft) {
        // Al corregir un campo se retira su error; el resto se revalida al guardar.
        // El resultado de una prueba anterior deja de valer en cuanto cambian los datos.
        edit { current ->
            current.copy(draft = draft, errors = current.errors - changedFields(current.draft, draft), test = current.test.afterEdit())
        }
    }

    fun updatePassword(password: String) {
        edit { it.copy(password = password, test = it.test.afterEdit()) }
    }

    fun setCountryExitEnabled(enabled: Boolean) {
        cancelOvpnImport()
        edit { it.copy(vpn = it.vpn.copy(enabled = enabled), routing = it.routing.withNewRuleExitFor(enabled), errors = it.errors - VPN_FIELDS) }
    }

    fun selectEngine(engine: CountryEngineKind) {
        if (engine !in state.value.engines) return
        cancelOvpnImport()
        edit { it.copy(vpn = it.vpn.copy(engine = engine), errors = it.errors - VPN_FIELDS) }
    }

    fun updateTailscaleControlUrl(url: String) = updateTailscale(ProfileField.TAILSCALE_CONTROL_URL) {
        // Otra red: los nodos encontrados ya no valen.
        it.copy(controlUrl = url, search = ExitNodeSearch.Idle)
    }

    fun updateTailscaleAuthKey(key: String) = updateTailscale(ProfileField.TAILSCALE_AUTH_KEY) { it.copy(authKey = key) }

    fun selectTailscaleExitNode(node: String) = updateTailscale(null) { it.copy(exitNode = node) }

    fun updateTailscaleHostname(hostname: String) = updateTailscale(null) { it.copy(hostname = hostname) }

    private fun updateTailscale(field: ProfileField?, change: (TailscaleDraft) -> TailscaleDraft) {
        edit { it.copy(vpn = it.vpn.copy(tailscale = change(it.vpn.tailscale)), errors = if (field == null) it.errors else it.errors - field) }
    }

    /**
     * Busca los nodos de salida de la red con la clave escrita, a través del proxy del formulario (sin guardarlo). Si solo
     * hay uno y no se eligió ninguno, queda elegido.
     */
    fun searchExitNodes() {
        val current = state.value
        if (current.vpn.tailscale.search == ExitNodeSearch.Running) return
        val tailscale = current.vpn.tailscale
        val profile = formProxy(current, tailscale.errors()) ?: return
        updateTailscale(null) { it.copy(search = ExitNodeSearch.Running) }
        viewModelScope.launch {
            val outcome = if (!localNetworkPermission.request()) {
                ExitNodeSearch.Failed(Res.string.error_tunnel_local_network_denied)
            } else {
                val listing = guarded("buscar los nodos de salida") {
                    catalog.listTailscaleExitNodes(
                        proxy = profile,
                        proxyPassword = current.password,
                        settings = currentSettings(),
                        exit = tailscale.toExit(),
                        secrets = CountryExitSecrets.Tailscale(tailscale.authKey.trim()),
                    )
                }
                when (listing) {
                    is ExitNodeListing.Found ->
                        if (listing.nodes.isEmpty()) ExitNodeSearch.Failed(Res.string.error_exit_search_no_nodes) else ExitNodeSearch.Found(listing.nodes)
                    is ExitNodeListing.Failed -> ExitNodeSearch.Failed(listing.failure.exitSearchReason)
                    null -> ExitNodeSearch.Failed(Res.string.error_exit_search_failed)
                }
            }
            state.update { it.copy(vpn = it.vpn.copy(tailscale = it.vpn.tailscale.withSearchOutcome(outcome))) }
        }
    }

    /**
     * El proxy del formulario, sin guardarlo, para salir por él. Si le faltan datos o hay [otherErrors], marca los errores
     * y devuelve null.
     */
    private fun formProxy(current: ProfileEditorUiState, otherErrors: Set<ProfileField> = emptySet()): ProxyProfile? {
        val validation = validator.validate(editingId ?: TEST_PROFILE_ID, current.draft)
        if (validation is ProfileValidation.Valid && otherErrors.isEmpty()) return validation.profile
        state.update { it.copy(errors = (validation as? ProfileValidation.Invalid)?.errors.orEmpty() + otherErrors) }
        return null
    }

    private fun currentSettings(): AppSettings = settings?.settings?.value ?: AppSettings()

    /** La persona eligió un archivo `.ovpn`: se comprueba enseguida, para avisar antes de guardar y no al conectar. */
    fun loadOvpnFile(fileName: String, text: String) {
        cancelOvpnImport()
        setOvpn { it.withOvpnFile(fileName, text) }
    }

    private fun setOvpn(change: (VpnDraft) -> VpnDraft) = edit {
        val vpn = change(it.vpn)
        it.copy(vpn = vpn, routing = it.routing.withNewRuleExitFor(vpn.enabled), errors = it.errors - ProfileField.VPN_FILE)
    }

    /**
     * Ofrece los servidores de [source] para elegir: los de la cuenta guardada si sigue vigente, sin red, o los que dé el
     * proveedor a través del proxy del formulario (sin guardarlo).
     */
    fun openOvpnSource(source: OvpnSource) {
        val current = state.value
        val importer = ovpnImporter ?: return
        if (current.isBusy || current.ovpnImport is OvpnImport.Loading || source.pageUrl != null) return
        requestOvpn(
            current,
            OvpnImport.Loading(source),
            offline = { importer.remembered(source)?.let { OvpnImport.Choosing(source, it.servers) } },
            denied = { OvpnImport.Failed(source, it) },
        ) { route ->
            when (val listing = importer.refresh(source, route)) {
                is OvpnListing.Ready -> OvpnImport.Choosing(source, listing.servers)
                is OvpnListing.Failed -> OvpnImport.Failed(source, listing.failure)
                OvpnListing.Cancelled -> OvpnImport.Idle
            }
        }
    }

    /** Pide otra vez la lista abierta. Si falla o se cierra el inicio de sesión, sigue la que había. */
    fun refreshOvpnServers() {
        val current = state.value
        val importer = ovpnImporter ?: return
        val choosing = current.idleChoosing() ?: return
        requestOvpn(current, choosing.copy(refreshing = true, failure = null), denied = { choosing.copy(failure = it) }) { route ->
            when (val listing = importer.refresh(choosing.source, route)) {
                is OvpnListing.Ready -> OvpnImport.Choosing(choosing.source, listing.servers)
                is OvpnListing.Failed -> choosing.copy(failure = listing.failure)
                OvpnListing.Cancelled -> choosing.copy(failure = null)
            }
        }
    }

    /** Borra del dispositivo la cuenta del proveedor de la lista abierta y la cierra. El formulario y los perfiles no cambian. */
    fun forgetOvpnAccount() {
        val importer = ovpnImporter ?: return
        val choosing = state.value.idleChoosing() ?: return
        state.update { it.copy(ovpnImport = OvpnImport.Idle) }
        ovpnJob = viewModelScope.launch {
            val forgotten = importer.forgetAccount(choosing.source)
            ensureActive()
            if (forgotten) return@launch
            // Se vuelve a la lista, para intentarlo otra vez, salvo que ya se esté pidiendo otra cosa.
            state.update {
                if (it.ovpnImport == OvpnImport.Idle) it.copy(ovpnImport = choosing.copy(failure = OvpnImportFailure.ForgetFailed)) else it
            }
        }
    }

    /** La lista abierta, si no hay nada pidiéndose desde ella. */
    private fun ProfileEditorUiState.idleChoosing(): OvpnImport.Choosing? = (ovpnImport as? OvpnImport.Choosing)?.takeUnless { it.isBusy }

    /** Baja el archivo de [server] y lo pone en el formulario con sus credenciales, en lugar de las que hubiera. */
    fun downloadOvpn(server: OvpnServer) {
        val current = state.value
        val importer = ovpnImporter ?: return
        val choosing = current.idleChoosing() ?: return
        requestOvpn(current, choosing.copy(downloading = server, failure = null), denied = { choosing.copy(failure = it) }) { route ->
            when (val download = importer.download(choosing.source, server, route)) {
                is OvpnDownload.Ready -> {
                    setOvpn { it.withProviderFile(download.file, download.credentials) }
                    state.update { it.copy(errors = it.errors - ProfileField.VPN_USERNAME) }
                    OvpnImport.Idle
                }
                is OvpnDownload.Failed -> {
                    val failure = OvpnImportFailure.Fetch(download.failure)
                    if (download.failure is OvpnFetch.InvalidSession) OvpnImport.Failed(choosing.source, failure) else choosing.copy(failure = failure)
                }
            }
        }
    }

    /**
     * Muestra [running] mientras [request] pide algo a un proveedor, y después lo que devuelva. Si se cancela, [request] no
     * vuelve y no cambia nada. Lo que dé [offline] se muestra sin pedir nada: ni red ni permiso para la red local.
     */
    private fun requestOvpn(
        current: ProfileEditorUiState,
        running: OvpnImport,
        offline: suspend () -> OvpnImport? = { null },
        denied: (OvpnImportFailure) -> OvpnImport,
        request: suspend (OvpnRoute) -> OvpnImport,
    ) {
        val proxy = formProxy(current)
        if (proxy == null) {
            // Los errores están en el formulario, detrás de la lista.
            cancelOvpnImport()
            return
        }
        val route = OvpnRoute.Profile(proxy, current.password, currentSettings())
        state.update { it.copy(ovpnImport = running) }
        ovpnJob = viewModelScope.launch {
            val outcome = offline() ?: run {
                val granted = localNetworkPermission.request()
                ensureActive()
                if (granted) request(route) else denied(OvpnImportFailure.LocalNetworkDenied)
            }
            state.update { it.copy(ovpnImport = outcome) }
        }
    }

    /** Deja lo que se esté pidiendo a un proveedor y cierra la lista de servidores, que se conserva para otra vez. */
    fun cancelOvpnImport() {
        ovpnJob?.cancel()
        state.update { it.copy(ovpnImport = OvpnImport.Idle) }
    }

    fun updateVpnUsername(username: String) {
        edit { it.copy(vpn = it.vpn.copy(username = username), errors = it.errors - ProfileField.VPN_USERNAME) }
    }

    fun updateVpnPassword(password: String) {
        edit { it.copy(vpn = it.vpn.copy(password = password)) }
    }

    fun setRoutingEnabled(enabled: Boolean) = updateRouting { it.withEnabled(enabled) }

    fun setDefaultExit(exit: RouteExit) = updateRouting { it.withDefaultExit(exit) }

    fun updateNewRule(text: String) {
        state.update { it.copy(routing = it.routing.withNewRule(text)) }
    }

    fun setNewRuleExit(exit: RouteExit) {
        state.update { it.copy(routing = it.routing.withNewRuleExit(exit)) }
    }

    /** Añade lo escrito al final de la lista; si no es un dominio ni una IP, solo lo marca como inválido. */
    fun addRule() {
        val rule = state.value.routing.parsedNewRule()
        if (rule == null) {
            state.update { it.copy(routing = it.routing.markInvalid()) }
            return
        }
        updateRouting { it.withRule(rule, clearText = true) }
    }

    fun addAppRule(packageName: String) {
        if (packageName.isBlank()) return
        updateRouting { it.withAppRule(packageName) }
    }

    fun setRuleExit(index: Int, exit: RouteExit) = updateRouting { it.withRuleExit(index, exit) }

    fun moveRule(index: Int, delta: Int) = updateRouting { it.withRuleMoved(index, delta) }

    fun removeRule(index: Int) = updateRouting { it.withRuleRemoved(index) }

    private fun updateRouting(change: (RoutingDraft) -> RoutingDraft) = edit { it.copy(routing = change(it.routing)) }

    /**
     * Un cambio de la persona: un aviso de guardado fallido anterior ya no vale. Escribir la regla nueva y añadir una
     * inválida no pasan por aquí: no lo borran (ADR 0006).
     */
    private inline fun edit(change: (ProfileEditorUiState) -> ProfileEditorUiState) = state.update { change(it).copy(saveFailure = null) }

    /**
     * La pantalla ya reaccionó al guardado y se cerró. Sin esto, [ProfileEditorUiState.saved] seguiría a true y, si el
     * sistema recreara la actividad antes de que este view model se descarte, la pantalla volvería a cerrarse.
     */
    fun savedHandled() {
        state.update { it.copy(saved = false) }
    }

    /** Prueba el proxy con lo que hay en el formulario, sin necesidad de guardarlo antes. */
    fun testProxy() {
        val current = state.value
        if (current.isBusy) return

        when (val validation = validator.validate(editingId ?: TEST_PROFILE_ID, current.draft)) {
            is ProfileValidation.Invalid -> state.update { it.copy(errors = validation.errors) }
            is ProfileValidation.Valid -> {
                state.update { it.copy(errors = emptySet(), test = ProxyTestUiState.Running) }
                viewModelScope.launch {
                    val outcome = if (localNetworkPermission.request()) {
                        ProxyTestUiState.Finished(proxyTester.test(validation.profile, current.password))
                    } else {
                        ProxyTestUiState.LocalNetworkDenied
                    }
                    // Si el formulario cambió mientras tanto, este resultado ya no le corresponde.
                    state.update { if (it.test == ProxyTestUiState.Running) it.copy(test = outcome) else it }
                }
            }
        }
    }

    fun save() {
        val current = state.value
        if (current.isBusy) return

        val validation = validator.validate(editingId ?: idGenerator.newId(), current.draft)
        val vpnErrors = current.vpn.errors()
        when {
            validation is ProfileValidation.Invalid -> state.update { it.copy(errors = validation.errors + vpnErrors) }
            vpnErrors.isNotEmpty() -> state.update { it.copy(errors = vpnErrors) }
            validation is ProfileValidation.Valid -> {
                state.update { it.copy(errors = emptySet(), isSaving = true, saveFailure = null) }
                viewModelScope.launch {
                    val exitWithSecrets = current.vpn.toExitAndSecrets()
                    val exit = exitWithSecrets?.first
                    val secrets = exitWithSecrets?.second
                    val profile = validation.profile.copy(countryExit = exit, routing = current.routing.rules, uciQuota = current.uciQuota)
                    val failure = catchingFailures(
                        onFailure = { e ->
                            logger.log(LogLevel.ERROR, TAG, "No se pudo guardar el perfil: ${e.message}")
                            classifyStorageError(e)
                        },
                    ) {
                        repository.save(profile, current.password, secrets)
                        null
                    }
                    state.update { it.copy(isSaving = false, saved = failure == null, saveFailure = failure) }
                }
            }
        }
    }

    /** Consultar (o no) la cuota de la UCI con este perfil. */
    fun setUciQuota(enabled: Boolean) {
        edit { it.copy(uciQuota = enabled) }
    }

    /** Frontera con la interfaz: un fallo del almacén se registra y se muestra, no tumba la app. */
    private suspend fun <T> guarded(action: String, block: suspend () -> T): T? = catchingFailures(
        onFailure = { e ->
            logger.log(LogLevel.ERROR, TAG, "No se pudo $action: ${e.message}")
            null
        },
    ) { block() }

    private fun changedFields(old: ProfileDraft, new: ProfileDraft): Set<ProfileField> = buildSet {
        if (old.name != new.name) add(ProfileField.NAME)
        if (old.host != new.host) add(ProfileField.HOST)
        if (old.port != new.port) add(ProfileField.PORT)
    }

    private fun ProxyProfile.toDraft() = ProfileDraft(
        name = name,
        host = host,
        port = port.toString(),
        protocol = protocol,
        username = username,
    )

    private fun ProxyTestUiState.afterEdit(): ProxyTestUiState =
        if (this == ProxyTestUiState.Running) this else ProxyTestUiState.Idle

    private companion object {
        const val TAG = "ProfileEditor"
        val VPN_FIELDS = setOf(
            ProfileField.VPN_FILE,
            ProfileField.VPN_USERNAME,
            ProfileField.TAILSCALE_CONTROL_URL,
            ProfileField.TAILSCALE_AUTH_KEY,
        )

        // La prueba no guarda nada: el perfil temporal solo necesita un id cualquiera.
        const val TEST_PROFILE_ID = "prueba"
    }
}
