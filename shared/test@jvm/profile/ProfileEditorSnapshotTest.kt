package org.uci.proxy.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.uci.proxy.core.model.CountryEngineKind
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.model.RouteRule
import org.uci.proxy.core.model.RoutingRules
import org.uci.proxy.core.model.RuleKind
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.profile.ProfileDraft
import org.uci.proxy.core.profile.ProfileField
import org.uci.proxy.core.proxy.ProxyTestResult
import org.uci.proxy.core.vpn.tailscale.TailscaleExitNode
import org.uci.proxy.ui.Snapshots
import kotlin.test.Test

/** El editor de perfil en sus estados principales, contra sus capturas de referencia (ver [Snapshots]). */
class ProfileEditorSnapshotTest {
    private val draft = ProfileDraft(name = "UCI Docente", host = "proxy.uci.cu", port = "8080", protocol = ProxyProtocol.HTTP, username = "ana.perez")
    private val engines = listOf(CountryEngineKind.OPENVPN, CountryEngineKind.TAILSCALE)

    private val states = mapOf(
        "new-with-errors" to ProfileEditorUiState(
            isNew = true,
            draft = ProfileDraft(host = "http://proxy", port = "99999"),
            errors = setOf(ProfileField.NAME, ProfileField.HOST, ProfileField.PORT),
            engines = engines,
        ),
        "openvpn-rules" to ProfileEditorUiState(
            isNew = false,
            draft = draft,
            password = "secreto",
            test = ProxyTestUiState.Finished(ProxyTestResult.Success),
            engines = engines,
            vpn = VpnDraft(enabled = true, engine = CountryEngineKind.OPENVPN, fileName = "canada_tcp.ovpn", ovpn = "…", username = "vpnuser", password = "x"),
            routing = RoutingDraft(
                rules = RoutingRules(
                    enabled = true,
                    defaultExit = RouteExit.PROXY,
                    rules = listOf(
                        RouteRule(RuleKind.DOMAIN, "netflix.com", RouteExit.VPN),
                        RouteRule(RuleKind.IP, "10.0.0.0/8", RouteExit.DIRECT),
                        RouteRule(RuleKind.APP, "com.whatsapp", RouteExit.DIRECT),
                        RouteRule(RuleKind.DOMAIN, "ads.example", RouteExit.BLOCK),
                    ),
                ),
                newRule = "hulu.com",
                newRuleExit = RouteExit.VPN,
            ),
        ),
        "rules-without-country" to ProfileEditorUiState(
            isNew = false,
            draft = draft,
            engines = engines,
            routing = RoutingDraft(
                rules = RoutingRules(enabled = true, rules = listOf(RouteRule(RuleKind.DOMAIN, "ads.example", RouteExit.BLOCK))),
            ),
        ),
        "tailscale-nodes" to ProfileEditorUiState(
            isNew = false,
            draft = draft,
            engines = engines,
            vpn = VpnDraft(
                enabled = true,
                engine = CountryEngineKind.TAILSCALE,
                tailscale = TailscaleDraft(
                    authKey = "tskey-auth-abc",
                    exitNode = "montreal",
                    search = ExitNodeSearch.Found(
                        listOf(
                            TailscaleExitNode(id = "1", name = "montreal", online = true, country = "Canadá", city = "Montreal"),
                            TailscaleExitNode(id = "2", name = "madrid", online = false, country = "España", city = "Madrid"),
                        ),
                    ),
                ),
            ),
        ),
    )

    private val source = OvpnSource("vpn", "Mi VPN", hasAccount = true)
    private val servers = listOf(
        OvpnServer("1", "NL-FREE#12", "NL", "Ámsterdam", load = 18),
        OvpnServer("2", "NL-FREE#46", "NL", "Róterdam", load = 57),
        OvpnServer("3", "US-FREE#9", "US", "Nueva York", load = 80),
        OvpnServer("4", "JP-FREE#3", "JP", "Tokio", load = 33),
        OvpnServer("5", "NL-FREE#50", "NL"),
    )

    private fun importing(import: OvpnImport) = ProfileEditorUiState(
        isNew = false,
        draft = draft,
        engines = engines,
        vpn = VpnDraft(enabled = true),
        ovpnSources = listOf(source, OvpnSource("web", "Otra VPN", "https://web.example/")),
        ovpnImport = import,
    )

    @Test
    fun ovpnProvidersMatchReferences() {
        val snapshots = Snapshots("profile-editor")
        mapOf(
            "providers" to OvpnImport.Idle,
            "providers-failed" to OvpnImport.Failed(source, OvpnImportFailure.Fetch(OvpnFetch.BlockedByProxy("403"))),
            "providers-loading" to OvpnImport.Loading(source),
        ).forEach { (name, import) ->
            snapshots.check("phone-$name", widthDp = 412, heightDp = 1900) {
                ProfileEditorScreen(
                    state = importing(import),
                    onDraftChange = {},
                    onPasswordChange = {},
                    onTest = {},
                    onSave = {},
                    onCancel = {},
                    vpnAvailable = true,
                )
            }
        }
        // Una hoja modal no se dibuja sin ventana: se captura su contenido.
        val downloading = OvpnImport.Choosing(source, servers, downloading = servers[1])
        val failed = OvpnImport.Choosing(source, servers, failure = OvpnImportFailure.Fetch(OvpnFetch.NoServer("2001")))
        mapOf(
            "countries" to (OvpnImport.Choosing(source, servers) to null),
            "countries-refreshing" to (OvpnImport.Choosing(source, servers, refreshing = true) to null),
            "servers-without-load" to (OvpnImport.Choosing(source, servers.map { it.copy(load = null) }) to "NL"),
            "servers-downloading" to (downloading to "NL"),
            "servers-failed" to (failed to "NL"),
        ).forEach { (name, content) ->
            val (choosing, country) = content
            snapshots.check("phone-ovpn-$name", widthDp = 412) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(ovpnPickerTitle(country), style = MaterialTheme.typography.titleLarge)
                    OvpnServerPicker(choosing, country, {}, CountryExitActions.None)
                }
            }
        }
        snapshots.assertAllMatch()
    }

    @Test
    fun profileEditorMatchesReferences() {
        val snapshots = Snapshots("profile-editor")
        states.forEach { (name, state) ->
            snapshots.check("phone-$name", widthDp = 412, heightDp = 2300) {
                ProfileEditorScreen(
                    state = state,
                    onDraftChange = {},
                    onPasswordChange = {},
                    onTest = {},
                    onSave = {},
                    onCancel = {},
                    vpnAvailable = true,
                )
            }
        }
        snapshots.assertAllMatch()
    }
}
