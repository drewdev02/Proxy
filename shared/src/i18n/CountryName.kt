package org.uci.proxy.i18n

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.app_text_language

/** El nombre del país [code] (ISO 3166-1 alfa-2) en [language] (BCP 47), o null si la plataforma no lo sabe. */
internal expect fun platformCountryName(code: String, language: String): String?

/** El nombre del país [code] en [language]; si no se sabe, el propio código. */
internal fun countryName(code: String, language: String): String {
    // «UK» está reservado en la norma para el Reino Unido y algunos servicios lo usan; las plataformas solo conocen «GB».
    val iso = code.uppercase().let { if (it == "UK") "GB" else it }
    return platformCountryName(iso, language)?.takeIf { it.isNotBlank() } ?: code
}

/** El idioma en que están los textos que se ven, que no es el del sistema si la app no está traducida a ese. */
@Composable
internal fun textLanguage(): String = stringResource(Res.string.app_text_language)
