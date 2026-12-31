package org.uci.proxy.profile

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import org.uci.proxy.core.fakes.MutableClock
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.model.CountryEngineKind
import org.uci.proxy.core.model.CountryExitSecrets
import org.uci.proxy.core.model.OvpnConfigError
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.ovpn.OvpnProviders
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.profile.ProfileDraft
import org.uci.proxy.core.profile.ProfileField
import org.uci.proxy.core.profile.ProfileValidator
import org.uci.proxy.fakes.FakeLocalNetworkPermission
import org.uci.proxy.fakes.FakeProfileRepository
import org.uci.proxy.fakes.FakeProxyTester
import org.uci.proxy.fakes.MainDispatcherTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Obtener el `.ovpn` de un proveedor desde el editor: del botón al formulario relleno. */
class ProfileEditorOvpnImportTest : MainDispatcherTest() {
    private val catalog = FakeOvpnCatalog()
    private val login = FakeOvpnLogin()
    private val permission = FakeLocalNetworkPermission()
    private val logger = RecordingLogger()
    private val stored = ProxyProfile("a1", "Otro", "otro.uci.cu", 3128, ProxyProtocol.HTTP, "ana")
    private val repository = FakeProfileRepository(listOf(stored))
    private val source = OvpnSource("vpn", "Mi VPN", hasAccount = true)

    private val storage = OvpnStorage(logger)
    private val clock = MutableClock()
    private val viewModel = editor()

    private fun editor() = ProfileEditorViewModel(
        repository,
        ProfileValidator(),
        idGenerator = { "nuevo" },
        FakeProxyTester(),
        permission,
        logger,
        ovpnImporter = OvpnImporter(
            OvpnProviders(listOf(TestProvider("vpn", "Mi VPN", OvpnAccess.BrowserLogin("https://vpn.example/login", "https://vpn.example/api", catalog)))),
            login,
            storage.store,
            clock,
            logger,
        ),
    )
    private val state get() = viewModel.uiState.value

    private fun fillForm(viewModel: ProfileEditorViewModel = this.viewModel) {
        viewModel.start(null)
        viewModel.updateDraft(ProfileDraft("UCI", "proxy.uci.cu", "3128", ProxyProtocol.HTTP, "ana"))
        viewModel.updatePassword("clave-proxy-secreta")
        viewModel.setCountryExitEnabled(true)
    }

    private fun openList() {
        fillForm()
        viewModel.openOvpnSource(source)
        assertEquals(OvpnImport.Choosing(source, listOf(freeServer)), state.ovpnImport)
    }

    @Test
    fun `the registered providers are offered`() {
        viewModel.start(null)

        assertEquals(listOf(source), state.ovpnSources)
    }

    @Test
    fun `choosing a server fills the file and the credentials and can be saved`() {
        openList()
        viewModel.updateVpnUsername("anterior")
        viewModel.updateVpnPassword("anterior")

        viewModel.downloadOvpn(freeServer)

        assertEquals(OvpnImport.Idle, state.ovpnImport)
        assertEquals("nl.ovpn", state.vpn.fileName)
        assertEquals("usuario-vpn", state.vpn.username, "el archivo no pide sufijo")
        assertEquals(VPN_PASSWORD, state.vpn.password)
        assertEquals(RouteExit.VPN, state.routing.newRuleExit)
        viewModel.save()
        assertEquals(CountryExitSecrets.OpenVpn(validOvpn, VPN_PASSWORD), repository.vpnSecrets["nuevo"])
    }

    @Test
    fun `the suffix the file asks for is added to the username of the account`() {
        catalog.file = { OvpnFetch.Success(OvpnFile("nl.ovpn", validOvpn, usernameSuffix = "+b:1")) }
        openList()

        viewModel.downloadOvpn(freeServer)

        assertEquals("usuario-vpn+b:1", state.vpn.username)
    }

    @Test
    fun `it clears the errors of the fields it fills`() {
        fillForm()
        viewModel.save()
        assertEquals(setOf(ProfileField.VPN_FILE, ProfileField.VPN_USERNAME), state.errors)

        viewModel.openOvpnSource(source)
        viewModel.downloadOvpn(freeServer)

        assertTrue(state.errors.isEmpty())
    }

    @Test
    fun `a file this client cannot use keeps the credentials that were written`() {
        catalog.file = { OvpnFetch.Success(OvpnFile("mal.ovpn", "client\ndev tap\n", usernameSuffix = null)) }
        openList()
        viewModel.updateVpnUsername("anterior")

        viewModel.downloadOvpn(freeServer)

        assertEquals(OvpnConfigError.TapNotSupported, state.vpn.fileError)
        assertEquals("anterior", state.vpn.username)
    }

    @Test
    fun `it goes out through the proxy of the form`() {
        openList()

        val route = assertIs<OvpnRoute.Profile>(catalog.routes.single())
        assertEquals("proxy.uci.cu", route.proxy.host)
        assertEquals("clave-proxy-secreta", route.password)
        assertEquals(listOf(stored), repository.profiles.value, "no guarda el perfil")
    }

    @Test
    fun `without the proxy data it marks what is missing`() {
        viewModel.start(null)

        viewModel.openOvpnSource(source)

        assertTrue(ProfileField.HOST in state.errors)
        assertEquals(0, login.logins)
        assertEquals(OvpnImport.Idle, state.ovpnImport)
    }

    @Test
    fun `without access to the local network it does not sign in`() {
        permission.granted = false
        fillForm()

        viewModel.openOvpnSource(source)

        assertEquals(OvpnImport.Failed(source, OvpnImportFailure.LocalNetworkDenied), state.ovpnImport)
        assertEquals(0, login.logins)
    }

    @Test
    fun `closing the web leaves the form as it was`() {
        login.candidates = emptyList()
        fillForm()

        viewModel.openOvpnSource(source)

        assertEquals(OvpnImport.Idle, state.ovpnImport)
    }

    @Test
    fun `a failure is shown with its provider`() {
        val failure = OvpnFetch.BlockedByProxy("403")
        catalog.servers = { failure }
        fillForm()

        viewModel.openOvpnSource(source)

        assertEquals(OvpnImport.Failed(source, OvpnImportFailure.Fetch(failure)), state.ovpnImport)
    }

    @Test
    fun `a failed download lets another server be chosen`() {
        val failure = OvpnFetch.NoServer("2001")
        catalog.file = { failure }
        openList()

        viewModel.downloadOvpn(freeServer)

        assertEquals(OvpnImport.Choosing(source, listOf(freeServer), failure = OvpnImportFailure.Fetch(failure)), state.ovpnImport)
        assertEquals("", state.vpn.ovpn)
    }

    @Test
    fun `changing the server does not sign in again`() {
        openList()
        viewModel.downloadOvpn(freeServer)

        viewModel.openOvpnSource(source)

        assertIs<OvpnImport.Choosing>(state.ovpnImport)
        assertEquals(1, login.logins)
    }

    @Test
    fun `the next editor opens the list without signing in or network or permission`() {
        openList()
        permission.granted = false
        val requests = catalog.calls.size

        val next = editor()
        fillForm(next)
        next.openOvpnSource(source)

        assertEquals(OvpnImport.Choosing(source, listOf(freeServer)), next.uiState.value.ovpnImport)
        assertEquals(1, login.logins)
        assertEquals(requests, catalog.calls.size)
        next.downloadOvpn(freeServer)
        assertEquals(
            OvpnImport.Choosing(source, listOf(freeServer), failure = OvpnImportFailure.LocalNetworkDenied),
            next.uiState.value.ovpnImport,
            "descargar sí sale a la red",
        )
    }

    @Test
    fun `refreshing shows the previous list until the new one arrives`() {
        openList()
        val gate = CompletableDeferred<Unit>()
        catalog.serversGate = gate
        val another = freeServer.copy(id = "nuevo")
        catalog.servers = { OvpnFetch.Success(listOf(another)) }

        viewModel.refreshOvpnServers()
        assertEquals(OvpnImport.Choosing(source, listOf(freeServer), refreshing = true), state.ovpnImport)
        viewModel.downloadOvpn(freeServer)
        assertTrue(catalog.downloads.isEmpty(), "mientras tanto no se elige")
        gate.complete(Unit)

        assertEquals(OvpnImport.Choosing(source, listOf(another)), state.ovpnImport)
        assertEquals(2, login.logins)
    }

    @Test
    fun `a refresh that is closed or fails goes back to the list`() {
        openList()
        val failure = OvpnFetch.BlockedByProxy("403")
        catalog.servers = { failure }
        viewModel.refreshOvpnServers()
        assertEquals(OvpnImport.Choosing(source, listOf(freeServer), failure = OvpnImportFailure.Fetch(failure)), state.ovpnImport)

        login.candidates = emptyList()
        viewModel.refreshOvpnServers()
        assertEquals(OvpnImport.Choosing(source, listOf(freeServer)), state.ovpnImport)
    }

    @Test
    fun `forgetting the account closes the list and leaves the form and the profiles`() {
        openList()
        viewModel.downloadOvpn(freeServer)
        val filled = state.vpn
        viewModel.openOvpnSource(source)

        viewModel.forgetOvpnAccount()

        assertEquals(OvpnImport.Idle, state.ovpnImport)
        assertEquals(filled, state.vpn)
        assertEquals(listOf(stored), repository.profiles.value)
        assertTrue(storage.isEmpty)
        viewModel.openOvpnSource(source)
        assertEquals(2, login.logins)
    }

    @Test
    fun `if the account cannot be deleted it says so`() {
        openList()
        storage.secrets.failOnRemove = true

        viewModel.forgetOvpnAccount()

        assertEquals(OvpnImport.Choosing(source, listOf(freeServer), failure = OvpnImportFailure.ForgetFailed), state.ovpnImport)
    }

    @Test
    fun `an account the service rejects is deleted and asks to sign in`() {
        val failure = OvpnFetch.InvalidSession("401")
        catalog.file = { failure }
        openList()

        viewModel.downloadOvpn(freeServer)

        assertEquals(OvpnImport.Failed(source, OvpnImportFailure.Fetch(failure)), state.ovpnImport)
        assertTrue(storage.isEmpty)
        viewModel.openOvpnSource(source)
        assertEquals(2, login.logins)
    }

    @Test
    fun `the servers are discarded if the form changes to another profile`() {
        val gate = CompletableDeferred<Unit>()
        catalog.serversGate = gate
        fillForm()
        viewModel.openOvpnSource(source)
        assertEquals(OvpnImport.Loading(source), state.ovpnImport)

        viewModel.start("a1")
        gate.complete(Unit)

        assertEquals(OvpnImport.Idle, state.ovpnImport)
        assertEquals(login.candidates, catalog.signedOut)
        catalog.serversGate = null
        viewModel.openOvpnSource(source)
        assertEquals(2, login.logins, "lo del formulario anterior no se conserva")
    }

    @Test
    fun `a result that arrives while the session closes is discarded too`() {
        val gate = CompletableDeferred<Unit>()
        catalog.signOutGate = gate
        fillForm()
        viewModel.openOvpnSource(source)

        viewModel.start("a1")
        gate.complete(Unit)

        assertEquals(OvpnImport.Idle, state.ovpnImport)
        assertEquals(login.candidates, catalog.signedOut)
    }

    @Test
    fun `the file is discarded if the form changes to another profile`() {
        val gate = CompletableDeferred<Unit>()
        catalog.downloadGate = gate
        openList()
        viewModel.downloadOvpn(freeServer)

        viewModel.start("a1")
        gate.complete(Unit)

        assertEquals("", state.vpn.ovpn)
        assertFalse(state.vpn.enabled)
    }

    @Test
    fun `closing the editor closes the session`() {
        catalog.serversGate = CompletableDeferred()
        fillForm()
        viewModel.openOvpnSource(source)

        viewModel.viewModelScope.cancel()

        assertEquals(login.candidates, catalog.signedOut)
    }

    @Test
    fun `it can be cancelled while signing in and while downloading`() {
        login.candidates = emptyList()
        login.gate = CompletableDeferred()
        fillForm()
        viewModel.openOvpnSource(source)
        viewModel.cancelOvpnImport()
        assertEquals(OvpnImport.Idle, state.ovpnImport)

        login.candidates = FakeOvpnLogin().candidates
        val download = CompletableDeferred<Unit>()
        catalog.downloadGate = download
        viewModel.openOvpnSource(source)
        viewModel.downloadOvpn(freeServer)
        assertEquals(freeServer, assertIs<OvpnImport.Choosing>(state.ovpnImport).downloading)
        viewModel.cancelOvpnImport()
        download.complete(Unit)

        assertEquals(OvpnImport.Idle, state.ovpnImport)
        assertEquals("", state.vpn.ovpn)
    }

    @Test
    fun `choosing a file by hand or another engine stops the import`() {
        catalog.downloadGate = CompletableDeferred()
        openList()
        viewModel.downloadOvpn(freeServer)
        viewModel.loadOvpnFile("mio.ovpn", validOvpn)
        assertEquals(OvpnImport.Idle, state.ovpnImport)
        assertEquals("mio.ovpn", state.vpn.fileName)

        viewModel.openOvpnSource(source)
        viewModel.selectEngine(CountryEngineKind.OPENVPN)
        assertEquals(OvpnImport.Idle, state.ovpnImport)
    }

    @Test
    fun `neither the state nor the log show the session or the passwords`() {
        val texts = mutableListOf<String>()
        openList()
        texts += state.toString()
        catalog.file = { error("respuesta con $VPN_PASSWORD y $SESSION_VALUE") }
        viewModel.downloadOvpn(freeServer)
        texts += state.toString()
        catalog.file = FakeOvpnCatalog().file
        viewModel.downloadOvpn(freeServer)
        assertEquals(VPN_PASSWORD, state.vpn.password)
        texts += state.toString()
        texts += logger.entries.map { it.second }

        listOf(SESSION_VALUE, VPN_PASSWORD, "clave-proxy-secreta").forEach { secret ->
            assertTrue(texts.none { secret in it }, "sale un secreto: $texts")
        }
    }
}
