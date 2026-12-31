package org.uci.proxy

import org.koin.dsl.koinApplication
import org.uci.proxy.core.ovpn.DesktopOvpnLogin
import org.uci.proxy.core.platform.JvmPlatformInfo
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.di.appModules
import kotlin.test.Test
import kotlin.test.assertIs

/** El módulo del escritorio, encima de los comunes. */
class DesktopAppModuleTest {
    @Test
    fun `the sign in with the browser replaces the one that does nothing`() {
        val app = koinApplication { modules(appModules + desktopAppModule(JvmPlatformInfo.fromSystemProperties())) }
        try {
            assertIs<DesktopOvpnLogin>(app.koin.get<OvpnLogin>())
        } finally {
            app.close()
        }
    }
}
