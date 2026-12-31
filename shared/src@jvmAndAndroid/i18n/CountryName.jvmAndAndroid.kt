package org.uci.proxy.i18n

import java.util.IllformedLocaleException
import java.util.Locale

internal actual fun platformCountryName(code: String, language: String): String? = try {
    Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.forLanguageTag(language))
} catch (_: IllformedLocaleException) {
    null
}
