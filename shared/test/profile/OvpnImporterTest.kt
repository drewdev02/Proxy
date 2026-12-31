package org.uci.proxy.profile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.uci.proxy.core.fakes.MutableClock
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Pedir a un proveedor los servidores y el archivo, con dobles del navegador y del servicio. */
class OvpnImporterTest {
    private val catalog = FakeOvpnCatalog()
    private val login = FakeOvpnLogin()
    private val logger = RecordingLogger()
    private val clock = MutableClock()
    private val storage = OvpnStorage(logger)
    private val source = OvpnSource("vpn", "Mi VPN", hasAccount = true)
    private val browser = TestProvider("vpn", "Mi VPN", OvpnAccess.BrowserLogin("https://vpn.example/login", "https://vpn.example/api", catalog))
    private val good = OvpnSession(mapOf("AUTH" to SESSION_VALUE))
    private val anonymous = OvpnSession(mapOf("visita" to "1"))

    private fun importer(vararg providers: OvpnProvider = arrayOf(browser), login: OvpnLogin = this.login) =
        OvpnImporter(OvpnProviders(providers.toList()), login, storage.store, clock, logger)

    /** Como el editor al pulsar el botón: lo recordado y, si no hay, el proveedor. */
    private suspend fun OvpnImporter.list() = remembered(source) ?: refresh(source, OvpnRoute.Direct)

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
    fun `the second time neither signs in nor asks for anything even in another editor`() = runTest {
        val first = importer()
        val servers = assertIs<OvpnListing.Ready>(first.list()).servers
        catalog.calls.clear()

        assertEquals(servers, assertIs<OvpnListing.Ready>(first.list()).servers)
        first.forget()
        assertEquals(servers, assertIs<OvpnListing.Ready>(first.list()).servers)
        val second = importer()
        assertEquals(servers, assertIs<OvpnListing.Ready>(second.list()).servers)
        val download = assertIs<OvpnDownload.Ready>(second.download(source, freeServer, OvpnRoute.Direct))

        assertEquals(VPN_PASSWORD, download.credentials.password)
        assertEquals(1, login.logins)
        assertTrue(catalog.calls.isEmpty())
    }

    @Test
    fun `the session is never saved and the credentials only in the secret store`() = runTest {
        importer().list()

        val saved = storage.cache.values.toString()
        assertFalse(SESSION_VALUE in saved || VPN_PASSWORD in saved || "usuario-vpn" in saved, saved)
        assertFalse(SESSION_VALUE in storage.secrets.secrets.toString())
        assertTrue(VPN_PASSWORD in storage.secrets.secrets.toString())
        assertNoSecretsLogged()
    }

    @Test
    fun `after an hour the load is no longer shown`() = runTest {
        val importer = importer()
        importer.list()

        clock.advance(59.minutes)
        assertEquals(listOf(freeServer), importer.remembered(source)?.servers)
        clock.advance(1.minutes)
        assertEquals(listOf(freeServer.copy(load = null)), importer.remembered(source)?.servers)
        assertEquals(listOf(freeServer.copy(load = null)), importer().remembered(source)?.servers)
    }

    @Test
    fun `after seven days it signs in again`() = runTest {
        val importer = importer()
        importer.list()
        clock.advance(7.days - 1.seconds)
        assertNotNull(importer.remembered(source))
        assertNotNull(importer().remembered(source))

        clock.advance(1.seconds)
        assertNull(importer().remembered(source))
        assertTrue(storage.isEmpty, "lo caducado se borra")
        assertNull(importer.remembered(source), "también caduca en memoria")
        importer.list()
        assertEquals(2, login.logins)
    }

    @Test
    fun `an account from the future has expired`() = runTest {
        importer().list()

        clock.advance(-1.seconds)

        assertNull(importer().remembered(source))
    }

    @Test
    fun `refreshing replaces the saved account`() = runTest {
        importer().list()
        catalog.credentials = { OvpnFetch.Success(OvpnCredentials("otro", "otra-clave", maxTier = 2)) }

        val refreshed = assertIs<OvpnListing.Ready>(importer().refresh(source, OvpnRoute.Direct))

        assertEquals(listOf(freeServer, paidServer), refreshed.servers)
        val next = importer()
        assertEquals(refreshed.servers, next.remembered(source)?.servers)
        assertEquals("otro", assertIs<OvpnDownload.Ready>(next.download(source, paidServer, OvpnRoute.Direct)).credentials.username)
        assertEquals(2, login.logins)
    }

    @Test
    fun `a refresh that is closed or fails keeps the saved account`() = runTest {
        val importer = importer()
        importer.list()

        catalog.servers = { OvpnFetch.UnexpectedAnswer("500") }
        assertIs<OvpnListing.Failed>(importer.refresh(source, OvpnRoute.Direct))
        login.candidates = emptyList()
        assertEquals(OvpnListing.Cancelled, importer.refresh(source, OvpnRoute.Direct))
        login.otherwise = OvpnLoginResult.Failed("sin WebView")
        assertIs<OvpnListing.Failed>(importer.refresh(source, OvpnRoute.Direct))

        assertEquals(listOf(freeServer), importer.remembered(source)?.servers)
        assertEquals(listOf(freeServer), importer().remembered(source)?.servers)
    }

    @Test
    fun `a refresh cancelled while the session closes keeps the saved account`() = runTest {
        importer().list()
        catalog.servers = { OvpnFetch.Success(listOf(freeServer, freeServer.copy(id = "nuevo"))) }
        catalog.signOutGate = CompletableDeferred()
        val importer = importer()
        val job = launch { importer.refresh(source, OvpnRoute.Direct) }
        runCurrent()

        job.cancel()
        catalog.signOutGate?.complete(Unit)
        job.join()

        assertEquals(listOf(freeServer), importer.remembered(source)?.servers)
    }

    @Test
    fun `forgetting the account deletes it everywhere`() = runTest {
        val importer = importer()
        importer.list()

        assertTrue(importer.forgetAccount(source))

        assertTrue(storage.isEmpty)
        assertNull(importer.remembered(source))
        assertNull(importer().remembered(source))
    }

    @Test
    fun `an account that could not be deleted can be tried again`() = runTest {
        val importer = importer()
        importer.list()
        storage.secrets.failOnRemove = true
        storage.cache.failOnRemove = true

        assertFalse(importer.forgetAccount(source))
        assertIs<OvpnDownload.Ready>(importer.download(source, freeServer, OvpnRoute.Direct))
        storage.secrets.failOnRemove = false
        storage.cache.failOnRemove = false

        assertTrue(importer.forgetAccount(source))
        assertTrue(storage.isEmpty)
    }

    @Test
    fun `without a store it goes on in memory`() = runTest {
        storage.secrets.failOnGet = true
        storage.secrets.failOnPut = true
        storage.cache.failOnPut = true
        val importer = importer()

        assertIs<OvpnListing.Ready>(importer.list())
        assertIs<OvpnListing.Ready>(importer.list())
        assertIs<OvpnDownload.Ready>(importer.download(source, freeServer, OvpnRoute.Direct))
        assertEquals(1, login.logins)

        importer().list()
        assertEquals(2, login.logins, "otro editor inicia sesión")
        assertNoSecretsLogged()
    }

    @Test
    fun `damaged data asks to sign in and is replaced`() = runTest {
        importer().list()
        storage.cache.values.keys.forEach { storage.cache.putString(it, "{") }

        assertIs<OvpnListing.Ready>(importer().list())
        assertEquals(2, login.logins)
        assertNotNull(importer().remembered(source))
    }

    @Test
    fun `an open catalogue refreshes without signing in`() = runTest {
        val open = TestProvider("vpn", "Mi VPN", OvpnAccess.Catalog(catalog))
        importer(open).list()

        val importer = importer(open)
        assertNotNull(importer.remembered(source))
        assertIs<OvpnListing.Ready>(importer.refresh(source, OvpnRoute.Direct))

        assertEquals(0, login.logins)
        assertEquals(2, catalog.calls.count { it == "servers" })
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
        assertTrue(storage.isEmpty)
        importer.list()

        assertEquals(2, login.logins)
    }

    @Test
    fun `an expired account that cannot be deleted is not used again`() = runTest {
        val importer = importer()
        importer.list()
        storage.secrets.failOnRemove = true
        storage.cache.failOnRemove = true
        catalog.file = { OvpnFetch.InvalidSession("401") }

        importer.download(source, freeServer, OvpnRoute.Direct)

        assertNull(importer.remembered(source))
    }

    private fun assertNoSecretsLogged() {
        val log = logger.entries.joinToString("\n") { it.second }
        assertFalse(SESSION_VALUE in log || VPN_PASSWORD in log, log)
    }

    @Suppress("OPT_IN_USAGE")
    private fun TestScope.runCurrent() = testScheduler.runCurrent()
}
