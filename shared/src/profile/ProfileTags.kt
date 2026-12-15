package org.uci.proxy.profile

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.profile_list_tag_country_exit
import org.uci.proxy.resources.profile_list_tag_rules
import org.uci.proxy.ui.components.UciStatusPill
import org.uci.proxy.ui.components.UciTone

/** Las etiquetas de un perfil: el protocolo, el motor de Otro País si lo usa (OpenVPN y Tailscale fallan y se configuran distinto) y si tiene reglas. */
@Composable
internal fun ProfileTags(profile: ProxyProfile) {
    UciStatusPill(profile.protocol.label)
    profile.countryExit?.let {
        UciStatusPill(stringResource(Res.string.profile_list_tag_country_exit, it.kind.label), tone = UciTone.Routing)
    }
    if (profile.routing.enabled) UciStatusPill(stringResource(Res.string.profile_list_tag_rules), tone = UciTone.Routing)
}

internal val ProxyProtocol.label: String
    get() = when (this) {
        ProxyProtocol.HTTP -> "HTTP"
        ProxyProtocol.SOCKS5 -> "SOCKS5"
    }
