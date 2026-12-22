package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.shared.AppText
import com.alirezaiyan.vokab.server.user.UserSettingsRepository
import org.springframework.stereotype.Component
import java.util.Locale

/** Push copy in one language. */
class PushTexts(val locale: Locale) {
    val isEnglish: Boolean get() = locale.language == Locale.ENGLISH.language

    operator fun get(key: String, vararg args: Any): String = AppText.get("notifications", locale, key, *args)

    /** `[key].one` or `[key].other` by [count], which becomes `{0}`; [args] follow. */
    fun count(key: String, count: Int, vararg args: Any): String =
        get(if (count == 1) "$key.one" else "$key.other", count, *args)

    /** Words store ISO codes ("de"); learners should read "German". Unknown codes stay as stored. */
    fun languageName(code: String): String {
        val name = Locale.forLanguageTag(code).getDisplayLanguage(locale)
        if (name.isBlank() || name.equals(code, ignoreCase = true)) return code
        // Some languages write these in lower case; here the name opens the line
        return name.replaceFirstChar { it.titlecase(locale) }
    }

    companion object {
        val ENGLISH = PushTexts(Locale.ENGLISH)

        fun of(languageCode: String?): PushTexts = AppText.localeOf(languageCode)?.let(::PushTexts) ?: ENGLISH
    }
}

/** The language a learner's app runs in, as it last reported with its push token. */
@Component
class PushLanguage(private val userSettingsRepository: UserSettingsRepository) {
    fun textsFor(userId: Long): PushTexts = PushTexts.of(userSettingsRepository.findByUserId(userId)?.languageCode)
}
