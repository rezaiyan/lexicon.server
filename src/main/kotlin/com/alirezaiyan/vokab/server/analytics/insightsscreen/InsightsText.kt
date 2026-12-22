package com.alirezaiyan.vokab.server.analytics.insightsscreen

import com.alirezaiyan.vokab.server.shared.AppText
import java.util.Locale

/** Insights copy from `i18n/insights*.properties`; a missing locale or key falls back to English. */
object InsightsText {
    fun get(locale: Locale, key: String, vararg args: Any): String = AppText.get("insights", locale, key, *args)
}

/** [key] in the snapshot's language, `{0}`, `{1}`… replaced by [args]. */
fun LearnerSnapshot.text(key: String, vararg args: Any): String = InsightsText.get(locale, key, *args)

/** `[key].one` or `[key].other` by [count], which becomes `{0}`; [args] follow as `{1}`…. */
fun LearnerSnapshot.countText(key: String, count: Int, vararg args: Any): String =
    text(if (count == 1) "$key.one" else "$key.other", count, *args)
