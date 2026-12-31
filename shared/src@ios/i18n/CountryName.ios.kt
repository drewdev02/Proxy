package org.uci.proxy.i18n

import platform.Foundation.NSLocale
import platform.Foundation.NSLocaleCountryCode

internal actual fun platformCountryName(code: String, language: String): String? =
    NSLocale(localeIdentifier = language).displayNameForKey(NSLocaleCountryCode, value = code)
