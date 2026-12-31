package org.uci.proxy.core.ovpn

import org.uci.proxy.core.port.PlatformKind
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoginBrowserFinderTest {
    private val windows = mapOf("ProgramFiles" to "C:\\Program Files", "ProgramFiles(x86)" to "C:\\Program Files (x86)", "LOCALAPPDATA" to "C:\\Users\\ana\\AppData\\Local")

    private fun find(platform: PlatformKind, vararg installed: String) = findLoginBrowser(platform, windows::get, "/Users/ana") { it in installed }

    @Test
    fun `each system is searched in its usual places`() {
        val places = mapOf(
            "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" to PlatformKind.MACOS,
            "/Users/ana/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge" to PlatformKind.MACOS,
            "/Applications/Chromium.app/Contents/MacOS/Chromium" to PlatformKind.MACOS,
            "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe" to PlatformKind.WINDOWS,
            "C:\\Users\\ana\\AppData\\Local\\Google\\Chrome\\Application\\chrome.exe" to PlatformKind.WINDOWS,
            "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe" to PlatformKind.WINDOWS,
            "/opt/google/chrome/chrome" to PlatformKind.LINUX,
            "/opt/microsoft/msedge/msedge" to PlatformKind.LINUX,
            "/usr/bin/chromium" to PlatformKind.LINUX,
        )
        for ((path, platform) in places) assertEquals(path, find(platform, path))
    }

    @Test
    fun `Chrome goes before Edge wherever it is`() {
        val chrome = "C:\\Users\\ana\\AppData\\Local\\Google\\Chrome\\Application\\chrome.exe"

        assertEquals(chrome, find(PlatformKind.WINDOWS, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", chrome))
    }

    @Test
    fun `without a compatible browser there is none`() {
        for (platform in PlatformKind.entries) assertNull(find(platform, "/usr/bin/firefox"), platform.name)
        assertNull(findLoginBrowser(PlatformKind.WINDOWS, env = { null }, home = "") { true }, "sin variables no se inventa ninguna ruta")
    }

    @Test
    fun `the command has a profile of its own and does not weaken the browser`() {
        val profile = Path.of("perfil de prueba")
        val direct = loginBrowserCommand("chrome", profile, proxyPort = null)

        assertEquals("chrome", direct.first())
        assertEquals("about:blank", direct.last())
        assertTrue(direct.containsAll(listOf("--user-data-dir=$profile", "--remote-debugging-port=0", "--no-proxy-server", "--disable-extensions", "--disable-sync", "--no-first-run")))
        assertFalse(direct.any { "proxy-server=" in it })
        val forbidden = listOf("ignore-certificate", "remote-allow-origins", "no-sandbox", "disable-web-security", "AutomationControlled", "user-agent", "headless")
        assertTrue((direct + loginBrowserCommand("chrome", profile, 8080)).none { argument -> forbidden.any { it in argument } })
    }

    @Test
    fun `with a proxy there is no other way out`() {
        val command = loginBrowserCommand("chrome", Path.of("p"), proxyPort = 41234)

        assertTrue(command.containsAll(listOf("--proxy-server=http://127.0.0.1:41234", "--proxy-bypass-list=<-loopback>", "--disable-quic")))
        assertFalse("--no-proxy-server" in command)
        assertTrue("disable_non_proxied_udp" in loginBrowserPreferences(throughProxy = true))
        assertFalse("webrtc" in loginBrowserPreferences(throughProxy = false))
    }
}
