package org.uci.proxy.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Por qué no se pudo conectar. Cada caso es lo más concreto que se sabe, con los datos que lo explican; la interfaz
 * elige la frase y qué ofrecer para arreglarlo. Viaja entre procesos en escritorio, así que es serializable.
 */
@Serializable
sealed interface TunnelFailure {
    // Permisos y sistema

    /** La persona no autorizó a la app a crear una conexión VPN (o, en escritorio, a correr el motor como administrador). */
    @Serializable
    @SerialName("vpn_permission_denied")
    data object VpnPermissionDenied : TunnelFailure

    /** Falta el permiso de red local, sin el cual no se alcanza el proxy. */
    @Serializable
    @SerialName("local_network_denied")
    data object LocalNetworkDenied : TunnelFailure

    /** El sistema no permitió crear la interfaz (en Android, por ejemplo, otra app con VPN siempre activa). */
    @Serializable
    @SerialName("interface_unavailable")
    data object InterfaceUnavailable : TunnelFailure

    /** El motor del túnel (un proceso aparte en escritorio) se detuvo sin avisar. */
    @Serializable
    @SerialName("engine_stopped")
    data object EngineStopped : TunnelFailure

    // Perfil

    /** El perfil elegido ya no existe. */
    @Serializable
    @SerialName("profile_not_found")
    data object ProfileNotFound : TunnelFailure

    // Red y proxy

    /** El equipo no tiene red. */
    @Serializable
    @SerialName("no_network")
    data object NoNetwork : TunnelFailure

    /** El nombre del servidor proxy no se pudo resolver a una dirección. */
    @Serializable
    @SerialName("proxy_host_unresolved")
    data class ProxyHostUnresolved(val host: String) : TunnelFailure

    /** No se llegó al proxy. */
    @Serializable
    @SerialName("proxy_unreachable")
    data class ProxyUnreachable(val kind: NetFailure) : TunnelFailure

    /** El proxy pide usuario y contraseña y el perfil no tiene. */
    @Serializable
    @SerialName("proxy_auth_required")
    data object ProxyAuthRequired : TunnelFailure

    /** El proxy rechazó el usuario o la contraseña del perfil. */
    @Serializable
    @SerialName("proxy_auth_failed")
    data object ProxyAuthFailed : TunnelFailure

    /** El proxy solo ofrece esquemas de autenticación que la app no implementa. */
    @Serializable
    @SerialName("proxy_auth_unsupported")
    data class ProxyAuthUnsupported(val schemes: List<String>) : TunnelFailure

    /** El servidor del perfil no habla el protocolo elegido (HTTP o SOCKS5). */
    @Serializable
    @SerialName("proxy_protocol_mismatch")
    data class ProxyProtocolMismatch(val issue: ProtocolIssue) : TunnelFailure

    // Otro País: configuración

    /** El perfil sale por Otro País, pero sus secretos (el .ovpn, la contraseña o la clave) no se pudieron leer. */
    @Serializable
    @SerialName("vpn_secrets_missing")
    data object VpnSecretsMissing : TunnelFailure

    /** El archivo .ovpn del perfil no sirve para este cliente. */
    @Serializable
    @SerialName("ovpn_invalid")
    data class OvpnInvalid(val error: OvpnConfigError) : TunnelFailure

    /** La configuración de Tailscale no es válida (la dirección del servidor de control, por ejemplo). */
    @Serializable
    @SerialName("tailscale_config_invalid")
    data object TailscaleConfigInvalid : TunnelFailure

    /** El motor de Otro País del perfil no está disponible en este equipo. */
    @Serializable
    @SerialName("engine_unavailable")
    data object EngineUnavailable : TunnelFailure

    // Otro País: conexión

    /** No se pudo llegar al servidor de Otro País a través del proxy. */
    @Serializable
    @SerialName("vpn_server_unreachable")
    data object VpnServerUnreachable : TunnelFailure

    /** El proxy respondió, pero su política no deja llegar a ningún servidor del perfil (403 o similar). */
    @Serializable
    @SerialName("vpn_server_blocked")
    data object VpnServerBlocked : TunnelFailure

    /** El servidor de Otro País rechazó las credenciales (usuario y contraseña de OpenVPN, clave de Tailscale). */
    @Serializable
    @SerialName("vpn_auth_failed")
    data object VpnAuthFailed : TunnelFailure

    /** La clave de autenticación de Tailscale caducó. */
    @Serializable
    @SerialName("tailscale_key_expired")
    data object TailscaleKeyExpired : TunnelFailure

    /** El handshake con el servidor OpenVPN falló; [subject] concreta el motivo (el cifrado, lo que dijo el servidor). */
    @Serializable
    @SerialName("vpn_handshake_failed")
    data class VpnHandshakeFailed(val issue: VpnHandshakeIssue, val subject: String? = null) : TunnelFailure

    /** Ya hay una sesión de Tailscale abierta en la app. */
    @Serializable
    @SerialName("tailscale_busy")
    data object TailscaleBusy : TunnelFailure

    /** El nodo de salida elegido ([name]) no existe en la red de Tailscale. */
    @Serializable
    @SerialName("exit_node_not_found")
    data class ExitNodeNotFound(val name: String) : TunnelFailure

    /** La red de Tailscale tiene varios nodos de salida y el perfil no eligió ninguno. */
    @Serializable
    @SerialName("exit_node_not_chosen")
    data object ExitNodeNotChosen : TunnelFailure

    /** Un fallo interno del motor de Otro País. */
    @Serializable
    @SerialName("engine_internal")
    data object EngineInternal : TunnelFailure
}

/**
 * Un código corto y estable por fallo: se muestra en la interfaz y se escribe en el registro, para encontrar el error
 * en él a partir de una captura.
 */
val TunnelFailure.code: String
    get() = when (this) {
        TunnelFailure.VpnPermissionDenied -> "SYS-VPN-PERMISSION"
        TunnelFailure.LocalNetworkDenied -> "SYS-LAN-PERMISSION"
        TunnelFailure.InterfaceUnavailable -> "SYS-INTERFACE"
        TunnelFailure.EngineStopped -> "SYS-ENGINE"
        TunnelFailure.ProfileNotFound -> "PRF-MISSING"
        TunnelFailure.NoNetwork -> "NET-OFFLINE"
        is TunnelFailure.ProxyHostUnresolved -> "PX-DNS"
        is TunnelFailure.ProxyUnreachable -> "PX-NET-${kind.name}"
        TunnelFailure.ProxyAuthRequired -> "PX-AUTH-REQUIRED"
        TunnelFailure.ProxyAuthFailed -> "PX-AUTH"
        is TunnelFailure.ProxyAuthUnsupported -> "PX-AUTH-SCHEME"
        is TunnelFailure.ProxyProtocolMismatch -> "PX-PROTO-${issue.name}"
        TunnelFailure.VpnSecretsMissing -> "VPN-SECRETS"
        is TunnelFailure.OvpnInvalid -> "VPN-OVPN-${error.code}"
        TunnelFailure.TailscaleConfigInvalid -> "TS-CONFIG"
        TunnelFailure.EngineUnavailable -> "VPN-ENGINE"
        TunnelFailure.VpnServerUnreachable -> "VPN-UNREACHABLE"
        TunnelFailure.VpnServerBlocked -> "VPN-BLOCKED"
        TunnelFailure.VpnAuthFailed -> "VPN-AUTH"
        TunnelFailure.TailscaleKeyExpired -> "TS-KEY-EXPIRED"
        is TunnelFailure.VpnHandshakeFailed -> "VPN-HANDSHAKE-${issue.name}"
        TunnelFailure.TailscaleBusy -> "TS-BUSY"
        is TunnelFailure.ExitNodeNotFound -> "TS-EXIT-NOT-FOUND"
        TunnelFailure.ExitNodeNotChosen -> "TS-EXIT-NOT-CHOSEN"
        TunnelFailure.EngineInternal -> "VPN-INTERNAL"
    }

/** La parte de [TunnelFailure.code] que dice qué tiene el `.ovpn`; fija, para que no cambie si se renombra una clase. */
private val OvpnConfigError.code: String
    get() = when (this) {
        is OvpnConfigError.UnclosedBlock -> "UNCLOSEDBLOCK"
        OvpnConfigError.NotAClient -> "NOTACLIENT"
        OvpnConfigError.TapNotSupported -> "TAPNOTSUPPORTED"
        OvpnConfigError.NoTcpServers -> "NOTCPSERVERS"
        OvpnConfigError.TlsAuthNotSupported -> "TLSAUTHNOTSUPPORTED"
        OvpnConfigError.TlsCryptV2NotSupported -> "TLSCRYPTV2NOTSUPPORTED"
        OvpnConfigError.ClientCertificateNotSupported -> "CLIENTCERTIFICATENOTSUPPORTED"
        is OvpnConfigError.CompressionNotSupported -> "COMPRESSIONNOTSUPPORTED"
        OvpnConfigError.MissingCa -> "MISSINGCA"
        OvpnConfigError.MissingTlsCrypt -> "MISSINGTLSCRYPT"
        OvpnConfigError.BadTlsCryptKey -> "BADTLSCRYPTKEY"
        OvpnConfigError.InvalidCa -> "INVALIDCA"
    }
