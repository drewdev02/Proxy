package org.uci.proxy

import org.koin.dsl.koinApplication
import org.uci.proxy.core.engine.PublicRoutes
import org.uci.proxy.core.packet.Ipv4Route
import org.uci.proxy.core.port.NameServiceReporter
import org.uci.proxy.core.port.PlatformKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** El módulo propio del proceso motor, que va encima de los del túnel. */
class EngineProcessModuleTest {
    private val forwarder = NameServiceReporter { _, _ -> }

    @Test
    fun `the routes given with --routes replace the public routes of the tunnel`() {
        val routes = listOf(Ipv4Route.parse("192.0.2.0/24"))
        val app = koinApplication { modules(engineProcessModule(PlatformKind.MACOS, forwarder, routes, dnsDomains = emptyList())) }
        try {
            assertEquals(PublicRoutes(routes), app.koin.get<PublicRoutes>())
            assertSame(forwarder, app.koin.get<NameServiceReporter>())
        } finally {
            app.close()
        }
    }

    @Test
    fun `without --routes the tunnel keeps its own public routes`() {
        val app = koinApplication { modules(engineProcessModule(PlatformKind.MACOS, forwarder, testRoutes = null, dnsDomains = emptyList())) }
        try {
            assertNull(app.koin.getOrNull<PublicRoutes>())
        } finally {
            app.close()
        }
    }
}
