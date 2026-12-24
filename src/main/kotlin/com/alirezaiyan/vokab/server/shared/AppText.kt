package com.alirezaiyan.vokab.server.shared

import java.util.Locale
import java.util.ResourceBundle

/** Text the server writes for learners, from `i18n/<bundle>*.properties` in the app's languages. */
object AppText {
    val SUPPORTED: List<Locale> =
        listOf("en", "de", "es", "fa", "fr", "ja", "ko", "pl", "zh").map(Locale::forLanguageTag)

    // No fallback to the JVM's default locale: an unsupported language gets the English base bundle.
    private val control = ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES)

    /** [key] in [locale], `{0}`, `{1}`… replaced by [args]. */
    fun get(bundle: String, locale: Locale, key: String, vararg args: Any): String {
        val pattern = ResourceBundle.getBundle("i18n/$bundle", locale, control).getString(key)
        return args.foldIndexed(pattern) { i, text, arg -> text.replace("{$i}", arg.toString()) }
    }

    /** The best supported language in an Accept-Language header; null when absent or unsupported. */
    fun localeOf(acceptLanguage: String?): Locale? =
        acceptLanguage
            ?.let { runCatching { Locale.LanguageRange.parse(it) }.getOrNull() }
            ?.let { Locale.lookup(it, SUPPORTED) }
}
