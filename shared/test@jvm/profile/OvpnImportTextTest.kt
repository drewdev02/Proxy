package org.uci.proxy.profile

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import org.uci.proxy.common.message
import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.model.OvpnConfigError
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.i18n.countryName
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Lo que se lee al obtener un `.ovpn` de un proveedor: los fallos y los nombres de los países. */
class OvpnImportTextTest {
    private val original = Locale.getDefault()

    @AfterTest
    fun restore() = Locale.setDefault(original)

    private fun text(language: String, content: @Composable () -> String): String {
        Locale.setDefault(Locale.forLanguageTag(language))
        var text = ""
        ImageComposeScene(10, 10) { text = content() }.use { it.render() }
        return text
    }

    private val failures = listOf(
        OvpnImportFailure.LocalNetworkDenied,
        OvpnImportFailure.LoginFailed,
        OvpnImportFailure.NoServersInPlan,
        OvpnImportFailure.ForgetFailed,
    ) + listOf(
        OvpnFetch.InvalidSession("detalle"),
        OvpnFetch.NoServer("detalle"),
        OvpnFetch.Unreachable(NetFailure.NO_NETWORK, "detalle"),
        OvpnFetch.Unreachable(NetFailure.TIMEOUT, "detalle"),
        OvpnFetch.Unreachable(NetFailure.RESET, "detalle"),
        OvpnFetch.ProxyAuthFailed("detalle"),
        OvpnFetch.BlockedByProxy("detalle"),
        OvpnFetch.UnusableFile(OvpnConfigError.TapNotSupported, "detalle"),
        OvpnFetch.UnexpectedAnswer("detalle"),
    ).map(OvpnImportFailure::Fetch)

    @Test
    fun `each failure has its own text in each language`() {
        listOf("es", "en").forEach { language ->
            val texts = failures.map { failure -> text(language) { failure.message("Mi VPN") } }
            assertTrue(texts.all { it.isNotBlank() && "detalle" !in it && "%1" !in it }, texts.toString())
            assertEquals(texts.size, texts.toSet().size, texts.toString())
        }
    }

    @Test
    fun `a proxy that blocks the service suggests importing a file from another network`() {
        assertEquals(
            "El proxy no deja llegar a Mi VPN. Puedes importar un archivo .ovpn bajado desde otra red.",
            text("es") { OvpnImportFailure.Fetch(OvpnFetch.BlockedByProxy("403")).message("Mi VPN") },
        )
    }

    @Test
    fun `countries are named in the language of the texts`() {
        assertEquals("Países Bajos", text("es") { ovpnPickerTitle("NL") })
        assertEquals("Netherlands", text("en") { ovpnPickerTitle("NL") })
        // Sin traducción al francés, los textos salen en español: los países también.
        assertEquals("Países Bajos", text("fr") { ovpnPickerTitle("NL") })
        assertEquals("Reino Unido", countryName("UK", "es"))
        assertEquals("¿?", countryName("¿?", "es"))
    }

    @Test
    fun `countries are sorted by name and can be found by name or code`() {
        val servers = listOf("NL", "DE", "NL", "ES").mapIndexed { index, code -> OvpnServer("$index", "$code#$index", code) }

        val countries = ovpnCountries(servers, "es")

        assertEquals(listOf("Alemania" to 1, "España" to 1, "Países Bajos" to 2), countries.map { it.name to it.servers })
        assertEquals(listOf("ES"), countries.filter { it.matches(" espa") }.map { it.code })
        assertEquals(listOf("DE"), countries.filter { it.matches("de") }.map { it.code })
    }
}
