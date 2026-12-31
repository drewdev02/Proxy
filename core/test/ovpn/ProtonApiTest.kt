package org.uci.proxy.core.ovpn

import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.OvpnConfigError
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Todos los datos son inventados. */
class ProtonApiTest {
    private val server = OvpnServer("abc==", "US-FREE#46", "US")
    private val key = (0 until 16).joinToString("\n") { "00112233445566778899aabbccddeeff" }

    private fun ovpn(comment: String = "", proto: String = "tcp") =
        "# Archivo de ejemplo\n$comment\nclient\ndev tun\nproto $proto\nremote 192.0.2.10 443\nauth-user-pass\n" +
            "<ca>\n-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n</ca>\n" +
            "<tls-crypt>\n-----BEGIN OpenVPN Static key V1-----\n$key\n-----END OpenVPN Static key V1-----\n</tls-crypt>\n"

    private fun <T> success(fetch: OvpnFetch<T>): T = assertIs<OvpnFetch.Success<T>>(fetch).value

    @Test
    fun `the list keeps the active servers with the best score first`() {
        val body = """{"Code":1000,"LogicalServers":[
            {"ID":"a","Name":"NL#1","ExitCountry":"NL","EntryCountry":"CH","City":"Amsterdam","Tier":2,"Load":80,"Score":2.5,"Status":1,"Features":4,"Servers":[{"EntryIP":"192.0.2.1","Status":1}]},
            {"ID":"b","Name":"US-FREE#46","ExitCountry":"US","City":null,"Tier":0,"Load":30,"Score":1.1,"Status":1,"Nuevo":{"x":1}},
            {"ID":"c","Name":"PL#1","ExitCountry":"PL","Tier":0,"Status":0}
        ]}"""

        assertEquals(
            listOf(
                OvpnServer("b", "US-FREE#46", "US", city = null, tier = 0, load = 30),
                OvpnServer("a", "NL#1", "NL", city = "Amsterdam", tier = 2, load = 80),
            ),
            success(ProtonApi.servers(200, body)),
        )
    }

    @Test
    fun `a server with only the essential fields is kept and one without id is not`() {
        val body = """{"LogicalServers":[{"ID":"a","ExitCountry":"NL"},{"Name":"sin id","ExitCountry":"NL"}]}"""

        assertEquals(listOf(OvpnServer("a", "NL", "NL")), success(ProtonApi.servers(200, body)))
    }

    @Test
    fun `an answer without the expected shape is unexpected`() {
        for (body in listOf("", "{", "[]", "{}", "<html></html>", """{"LogicalServers":[{"Otro":1}]}""")) {
            assertIs<OvpnFetch.UnexpectedAnswer>(ProtonApi.servers(200, body), body)
        }
        for (body in listOf("{", "{}", """{"VPN":{"Name":"ana"}}""")) {
            assertIs<OvpnFetch.UnexpectedAnswer>(ProtonApi.credentials(200, body), body)
        }
    }

    @Test
    fun `the credentials are those of OpenVPN with the reach of the plan`() {
        val credentials = success(ProtonApi.credentials(200, """{"Code":1000,"VPN":{"Name":"ana123","Password":"inventada","MaxTier":2,"X":1}}"""))

        assertEquals(listOf("ana123", "inventada", 2), listOf(credentials.username, credentials.password, credentials.maxTier))
    }

    @Test
    fun `an unreadable answer does not leak the password in its message`() {
        val failure = assertIs<OvpnFetch.UnexpectedAnswer>(
            ProtonApi.credentials(200, """{"VPN":{"Name":"ana123","Password":"inventada","MaxTier":"mucho"}}"""),
        )

        assertFalse("inventada" in failure.toString() || "ana123" in failure.toString())
    }

    @Test
    fun `errors are told apart by status and code`() {
        assertIs<OvpnFetch.InvalidSession>(ProtonApi.servers(401, """{"Code":401,"Error":"Invalid access token"}"""))
        assertIs<OvpnFetch.InvalidSession>(ProtonApi.servers(401, "no es json"))
        assertIs<OvpnFetch.NoServer>(ProtonApi.file(server, 400, """{"Code":2001,"Error":"No server available"}"""))
        assertIs<OvpnFetch.UnexpectedAnswer>(ProtonApi.file(server, 400, """{"Code":5,"Error":"Otra cosa"}"""))
        assertIs<OvpnFetch.UnexpectedAnswer>(ProtonApi.servers(503, "<html></html>"))
        assertIs<OvpnFetch.UnexpectedAnswer>(ProtonApi.servers(302, ""))
    }

    @Test
    fun `the suffix of the user name comes from the comment of the file`() {
        val text = ovpn(comment = "# Please use \"ana123+b:0\" as the username")
        val file = success(ProtonApi.file(server, 200, text))

        assertEquals("+b:0", file.usernameSuffix)
        assertEquals(text, file.text)
        assertEquals("proton-US-FREE-46.ovpn", file.fileName)
    }

    @Test
    fun `without the comment there is no suffix`() {
        assertNull(success(ProtonApi.file(server, 200, ovpn())).usernameSuffix)
        assertNull(ProtonApi.usernameSuffix("setenv X Please use \"ana+b:0\"\n# Please use \"ana\""), "solo cuenta un comentario con un sufijo")
    }

    @Test
    fun `a file this client cannot use says why`() {
        val failure = assertIs<OvpnFetch.UnusableFile>(ProtonApi.file(server, 200, ovpn(proto = "udp")))

        assertEquals(OvpnConfigError.NoTcpServers, failure.error)
    }

    @Test
    fun `something that is not a profile is unexpected`() {
        assertIs<OvpnFetch.UnexpectedAnswer>(ProtonApi.file(server, 200, "<html>Inicia sesión</html>"))
    }

    @Test
    fun `the session headers come from the AUTH cookie`() {
        val headers = ProtonApi.sessionHeaders(OvpnSession(mapOf("Session-Id" to "z", "AUTH-uid1" to "valor")))

        assertEquals(listOf(mapOf("Cookie" to "AUTH-uid1=valor", "x-pm-uid" to "uid1", "x-pm-appversion" to "Other")), headers)
    }

    @Test
    fun `a session without a usable AUTH cookie gives no headers`() {
        for (cookies in listOf(emptyMap(), mapOf("Session-Id" to "z"), mapOf("AUTH-" to "v"), mapOf("AUTH-u" to ""), mapOf("AUTH-u" to "a\r\nb"), mapOf("AUTH-u" to "a; b=c"))) {
            assertEquals(emptyList(), ProtonApi.sessionHeaders(OvpnSession(cookies)), cookies.toString())
        }
    }

    @Test
    fun `each usable AUTH cookie is a session and the last ones go first`() {
        val cookies = mapOf("AUTH-vieja" to "a", "Tag" to "x", "AUTH-rota" to "a b", "AUTH-nueva" to "b")

        assertEquals(listOf("nueva", "vieja"), ProtonApi.sessionHeaders(OvpnSession(cookies)).map { it["x-pm-uid"] })
    }

    @Test
    fun `a 403 of Proton is a session without permission and one of a proxy is not`() {
        val proton = """{"Code":9999,"Error":"Sin permiso"}"""
        assertIs<OvpnFetch.InvalidSession>(ProtonApi.servers(403, proton))
        assertIs<OvpnFetch.InvalidSession>(ProtonApi.credentials(403, proton))
        assertIs<OvpnFetch.InvalidSession>(ProtonApi.signedOut(403, proton))
        // El plan puede no llegar a ese servidor: no es la sesión.
        assertIs<OvpnFetch.UnexpectedAnswer>(ProtonApi.file(server, 403, proton))
        for (body in listOf("", "<html>Access Denied</html>", "{}")) {
            assertIs<OvpnFetch.UnexpectedAnswer>(ProtonApi.credentials(403, body), body)
        }
    }

    @Test
    fun `secrets do not show in toString`() {
        val profile = ProxyProfile("p1", "UCI", "proxy.example", 3128, ProxyProtocol.HTTP, "ana")
        val shown = listOf(
            OvpnSession(mapOf("AUTH-uid1" to "secreto")),
            OvpnCredentials("usuario-secreto", "secreto", 0),
            OvpnFetch.Success(OvpnCredentials("usuario-secreto", "secreto", 0)),
            OvpnFile("a.ovpn", "texto secreto", "+b:0"),
            OvpnRoute.Profile(profile, "secreto", AppSettings()),
        ).joinToString()

        assertFalse("secreto" in shown || "uid1" in shown, shown)
    }
}
