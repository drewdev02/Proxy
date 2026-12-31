package org.uci.proxy.profile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.ovpn.OvpnProviders
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnProvider
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Pedir a un proveedor los servidores y el archivo, con dobles del navegador y del servicio. */
class OvpnImporterTest {
    private val catalog = FakeOvpnCatalog()
    private val login = FakeOvpnLogin()
    private val logger = RecordingLogger()
    private val source = OvpnSource("vpn", "Mi VPN")
    private val browser = TestProvider("vpn", "Mi VPN", OvpnAccess.BrowserLogin("https://vpn.example/login", "https://vpn.example/api", catalog))
    private val good = OvpnSession(mapOf("AUTH" to SESSION_VALUE))
    private val anonymous = OvpnSession(mapOf("visita" to "1"))

    private fun importer(vararg providers: OvpnProvider = arrayOf(browser), login: OvpnLogin = this.login) =
        OvpnImporter(OvpnProviders(providers.toList()), login, logger)

    private suspend fun OvpnImporter.list() = list(source, OvpnRoute.Direct)

    private suspend fun failureOf(importer: OvpnImporter): OvpnImportFailure = assertIs<OvpnListing.Failed>(importer.list()).failure

    @Test
    fun `providers that need a browser are only offered where there is one`() {
        val web = TestProvider("web", "Solo web", OvpnAccess.Web("https://web.example/"))
        val open = TestProvider("abierta", "Abierta", OvpnAccess.Catalog(catalog))
        val rest = listOf(OvpnSource("web", "Solo web", "https://web.example/"), OvpnSource("abierta", "Abierta"))

        assertEquals(listOf(source) + rest, importer(browser, web, open).sources)
        assertEquals(rest, importer(browser, web, open, login = OvpnLogin.None).sources)
    }

    @Test
    fun `signing in gives the servers of the plan in their order and closes the session`() = runTest {
        val another = OvpnServer("s3", "AA#1", "AA", tier = 0)
        catalog.servers = { OvpnFetch.Success(listOf(paidServer, freeServer, another)) }

        val listing = assertIs<OvpnListing.Ready>(importer().list())

        assertEquals(listOf(freeServer, another), listing.servers)
        assertEquals(login.candidates, catalog.signedOut)
    }

    @Test
    fun `a session is only accepted once it gives credentials`() = runTest {
        login.candidates = listOf(anonymous, good, good)
        val answers = ArrayDeque(
            listOf(
                OvpnFetch.InvalidSession("401"),
                OvpnFetch.Unreachable(NetFailure.TIMEOUT, "lento"),
                OvpnFetch.Success(OvpnCredentials("u", VPN_PASSWORD, 0)),
            ),
        )
        catalog.credentials = { answers.removeFirst() }

        assertIs<OvpnListing.Ready>(importer().list())

        assertTrue(answers.isEmpty())
        assertEquals(listOf("credentials", "credentials", "credentials", "servers"), catalog.calls)
        assertEquals(listOf(good), catalog.signedOut)
    }

    @Test
    fun `an exception while checking a session does not end the sign-in`() = runTest {
        login.candidates = listOf(anonymous, good)
        catalog.credentials = { if (it === good) OvpnFetch.Success(OvpnCredentials("u", VPN_PASSWORD, 0)) else error("respuesta con $VPN_PASSWORD") }

        assertIs<OvpnListing.Ready>(importer().list())
        assertNoSecretsLogged()
    }

    @Test
    fun `closing the web is not an error`() = runTest {
        login.candidates = listOf(anonymous)
        catalog.credentials = { OvpnFetch.InvalidSession("401") }

        assertEquals(OvpnListing.Cancelled, importer().list())
        assertTrue(catalog.signedOut.isEmpty(), "no había ninguna sesión que cerrar")
    }

    @Test
    fun `a session that could not be checked is closed too`() = runTest {
        catalog.credentials = { OvpnFetch.UnexpectedAnswer("503") }

        assertEquals(OvpnListing.Cancelled, importer().list())
        assertEquals(login.candidates, catalog.signedOut)
    }

    @Test
    fun `a failed sign-in says so`() = runTest {
        login.candidates = emptyList()
        login.otherwise = OvpnLoginResult.Failed("sin WebView")

        assertEquals(OvpnImportFailure.LoginFailed, failureOf(importer()))
        assertTrue(logger.entries.any { "sin WebView" in it.second })
    }

    @Test
    fun `the session is closed when the servers fail`() = runTest {
        val failure = OvpnFetch.BlockedByProxy("403")
        catalog.servers = { failure }

        assertEquals(OvpnImportFailure.Fetch(failure), failureOf(importer()))
        assertEquals(login.candidates, catalog.signedOut)
    }

    @Test
    fun `the session is closed when the servers throw`() = runTest {
        catalog.servers = { error("cookie $SESSION_VALUE") }

        assertIs<OvpnImportFailure.Fetch>(failureOf(importer()))
        assertEquals(login.candidates, catalog.signedOut)
        assertNoSecretsLogged()
    }

    @Test
    fun `cancelling closes the session before finishing`() = runTest {
        catalog.serversGate = CompletableDeferred()
        catalog.signOutGate = CompletableDeferred()
        val job = launch { importer().list() }
        runCurrent()
        assertEquals("servers", catalog.calls.last())

        launch { job.cancelAndJoin() }
        runCurrent()
        assertFalse(job.isCompleted, "espera a que se cierre la sesión")
        catalog.signOutGate?.complete(Unit)
        job.join()

        assertEquals(login.candidates, catalog.signedOut)
    }

    @Test
    fun `a sign-out that fails does not spoil the list`() = runTest {
        catalog.closed = { OvpnFetch.UnexpectedAnswer("500") }

        assertIs<OvpnListing.Ready>(importer().list())
    }

    @Test
    fun `a timeout inside the service is a failure and not a cancellation`() = runTest {
        catalog.serversGate = CompletableDeferred()
        val slow = object : org.uci.proxy.core.port.OvpnCatalog by catalog {
            override suspend fun servers(session: OvpnSession?, route: OvpnRoute) = withTimeout(10) { catalog.servers(session, route) }
        }

        assertIs<OvpnImportFailure.Fetch>(failureOf(importer(TestProvider("vpn", "Mi VPN", OvpnAccess.Catalog(slow)))))
    }

    @Test
    fun `a plan without servers says so`() = runTest {
        catalog.servers = { OvpnFetch.Success(listOf(paidServer)) }

        assertEquals(OvpnImportFailure.NoServersInPlan, failureOf(importer()))
    }

    @Test
    fun `an open catalogue is asked without signing in`() = runTest {
        val importer = importer(TestProvider("vpn", "Mi VPN", OvpnAccess.Catalog(catalog)), login = OvpnLogin.None)

        assertEquals(listOf(freeServer), assertIs<OvpnListing.Ready>(importer.list()).servers)
        assertTrue(catalog.signedOut.isEmpty())
    }

    @Test
    fun `the list is remembered until it is forgotten`() = runTest {
        val importer = importer()
        importer.list()
        importer.list()
        assertEquals(1, login.logins)

        importer.forget()
        importer.list()
        assertEquals(2, login.logins)
    }

    @Test
    fun `the file is downloaded without a session`() = runTest {
        val importer = importer()
        importer.list()

        val download = assertIs<OvpnDownload.Ready>(importer.download(source, freeServer, OvpnRoute.Direct))

        assertEquals("nl.ovpn", download.file.fileName)
        assertEquals("usuario-vpn", download.credentials.username)
        assertEquals(listOf<Pair<OvpnServer, OvpnSession?>>(freeServer to null), catalog.downloads)
    }

    @Test
    fun `an expired account signs in again the next time`() = runTest {
        val importer = importer()
        importer.list()
        catalog.file = { OvpnFetch.InvalidSession("401") }

        assertIs<OvpnDownload.Failed>(importer.download(source, freeServer, OvpnRoute.Direct))
        importer.list()

        assertEquals(2, login.logins)
    }

    private fun assertNoSecretsLogged() {
        val log = logger.entries.joinToString("\n") { it.second }
        assertFalse(SESSION_VALUE in log || VPN_PASSWORD in log, log)
    }

    @Suppress("OPT_IN_USAGE")
    private fun TestScope.runCurrent() = testScheduler.runCurrent()
}
