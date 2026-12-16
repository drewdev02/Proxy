package org.uci.proxy.core.port

import org.uci.proxy.core.model.OvpnConfigError
import org.uci.proxy.core.model.ProtocolIssue
import org.uci.proxy.core.model.VpnHandshakeIssue
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Los códigos se muestran en la interfaz y quedan en el registro guardado: si uno cambia, ya no se encuentra el error de
 * una captura antigua. Esta prueba los fija tal cual; renombrar una clase o un caso no debe moverlos.
 */
class TunnelFailureCodeTest {
    @Test
    fun `cada fallo tiene su código fijo`() {
        val expected = mapOf(
            TunnelFailure.VpnPermissionDenied to "SYS-VPN-PERMISSION",
            TunnelFailure.LocalNetworkDenied to "SYS-LAN-PERMISSION",
            TunnelFailure.InterfaceUnavailable to "SYS-INTERFACE",
            TunnelFailure.EngineStopped to "SYS-ENGINE",
            TunnelFailure.ProfileNotFound to "PRF-MISSING",
            TunnelFailure.NoNetwork to "NET-OFFLINE",
            TunnelFailure.ProxyHostUnresolved("proxy.uci.cu") to "PX-DNS",
            TunnelFailure.ProxyAuthRequired to "PX-AUTH-REQUIRED",
            TunnelFailure.ProxyAuthFailed to "PX-AUTH",
            TunnelFailure.ProxyAuthUnsupported(listOf("Kerberos")) to "PX-AUTH-SCHEME",
            TunnelFailure.VpnSecretsMissing to "VPN-SECRETS",
            TunnelFailure.TailscaleConfigInvalid to "TS-CONFIG",
            TunnelFailure.EngineUnavailable to "VPN-ENGINE",
            TunnelFailure.VpnServerUnreachable to "VPN-UNREACHABLE",
            TunnelFailure.VpnServerBlocked to "VPN-BLOCKED",
            TunnelFailure.VpnAuthFailed to "VPN-AUTH",
            TunnelFailure.TailscaleKeyExpired to "TS-KEY-EXPIRED",
            TunnelFailure.TailscaleBusy to "TS-BUSY",
            TunnelFailure.ExitNodeNotFound("nodo") to "TS-EXIT-NOT-FOUND",
            TunnelFailure.ExitNodeNotChosen to "TS-EXIT-NOT-CHOSEN",
            TunnelFailure.EngineInternal to "VPN-INTERNAL",
        )
        expected.forEach { (failure, code) -> assertEquals(code, failure.code, "$failure") }
    }

    @Test
    fun `los fallos con detalle llevan el código del detalle`() {
        val net = listOf(
            "NO_NETWORK", "NAME_NOT_FOUND", "REFUSED", "TIMEOUT", "NO_ROUTE", "RESET", "CLOSED", "PROTOCOL", "OTHER",
        )
        assertEquals(net.map { "PX-NET-$it" }, NetFailure.entries.map { TunnelFailure.ProxyUnreachable(it).code })

        val protocol = listOf("NOT_HTTP_PROXY", "NOT_SOCKS5", "BAD_SOCKS5_REPLY", "BAD_NTLM_CHALLENGE", "NO_CONNECTOR")
        assertEquals(protocol.map { "PX-PROTO-$it" }, ProtocolIssue.entries.map { TunnelFailure.ProxyProtocolMismatch(it).code })

        val handshake = listOf(
            "TIMEOUT", "CLOSED", "SERVER_CERTIFICATE", "TLS_FAILED", "UNSUPPORTED_CIPHER", "UNSUPPORTED_SERVER",
            "SESSION_ENDED", "UNAVAILABLE",
        )
        assertEquals(handshake.map { "VPN-HANDSHAKE-$it" }, VpnHandshakeIssue.entries.map { TunnelFailure.VpnHandshakeFailed(it).code })
    }

    @Test
    fun `los fallos del ovpn llevan el nombre del error en mayúsculas y sin separar`() {
        val expected = mapOf(
            OvpnConfigError.UnclosedBlock("ca") to "VPN-OVPN-UNCLOSEDBLOCK",
            OvpnConfigError.NotAClient to "VPN-OVPN-NOTACLIENT",
            OvpnConfigError.TapNotSupported to "VPN-OVPN-TAPNOTSUPPORTED",
            OvpnConfigError.NoTcpServers to "VPN-OVPN-NOTCPSERVERS",
            OvpnConfigError.TlsAuthNotSupported to "VPN-OVPN-TLSAUTHNOTSUPPORTED",
            OvpnConfigError.TlsCryptV2NotSupported to "VPN-OVPN-TLSCRYPTV2NOTSUPPORTED",
            OvpnConfigError.ClientCertificateNotSupported to "VPN-OVPN-CLIENTCERTIFICATENOTSUPPORTED",
            OvpnConfigError.CompressionNotSupported("lz4-v2") to "VPN-OVPN-COMPRESSIONNOTSUPPORTED",
            OvpnConfigError.MissingCa to "VPN-OVPN-MISSINGCA",
            OvpnConfigError.MissingTlsCrypt to "VPN-OVPN-MISSINGTLSCRYPT",
            OvpnConfigError.BadTlsCryptKey to "VPN-OVPN-BADTLSCRYPTKEY",
            OvpnConfigError.InvalidCa to "VPN-OVPN-INVALIDCA",
        )
        expected.forEach { (error, code) -> assertEquals(code, TunnelFailure.OvpnInvalid(error).code, "$error") }
    }
}
