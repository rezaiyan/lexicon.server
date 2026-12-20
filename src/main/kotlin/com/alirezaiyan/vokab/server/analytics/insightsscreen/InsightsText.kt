package com.alirezaiyan.vokab.server.analytics.insightsscreen

import java.util.Locale
import java.util.ResourceBundle

/** Insights copy from `i18n/insights*.properties`; a missing locale or key falls back to English. */
object InsightsText {
    val SUPPORTED: List<Locale> =
        listOf("en", "de", "es", "fa", "fr", "ja", "ko", "pl", "zh").map(Locale::forLanguageTag)

    // No fallback to the JVM's default locale: an unsupported language gets the English base bundle.
    private val control = ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES)

    fun get(locale: Locale, key: String, vararg args: Any): String {
        val pattern = ResourceBundle.getBundle("i18n/insights", locale, control).getString(key)
        return args.foldIndexed(pattern) { i, text, arg -> text.replace("{$i}", arg.toString()) }
    }
}

/** [key] in the snapshot's language, `{0}`, `{1}`… replaced by [args]. */
fun LearnerSnapshot.text(key: String, vararg args: Any): String = InsightsText.get(locale, key, *args)

/** `[key].one` or `[key].other` by [count], which becomes `{0}`; [args] follow as `{1}`…. */
fun LearnerSnapshot.countText(key: String, count: Int, vararg args: Any): String =
    text(if (count == 1) "$key.one" else "$key.other", count, *args)
