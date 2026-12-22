package com.alirezaiyan.vokab.server.analytics.insightsscreen

import com.alirezaiyan.vokab.server.analytics.insightsscreen.rules.StreakAtRiskRule
import com.alirezaiyan.vokab.server.shared.AppText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.Properties

class InsightsTextTest {

    private fun keys(bundle: String, suffix: String): Set<String> = Properties().apply {
        val stream = requireNotNull(InsightsTextTest::class.java.getResourceAsStream("/i18n/$bundle$suffix.properties")) { suffix }
        stream.reader(Charsets.UTF_8).use { load(it) }
    }.stringPropertyNames()

    @Test
    fun `every language has exactly the English keys`() {
        listOf("insights", "links", "notifications").forEach { bundle ->
            val english = keys(bundle, "")
            AppText.SUPPORTED.filter { it.language != "en" }.forEach { locale ->
                assertEquals(english, keys(bundle, "_${locale.language}"), "${bundle}_${locale.language}.properties")
            }
        }
    }

    @Test
    fun `hero and coach copy follow the snapshot locale`() {
        val german = snapshot(locale = Locale.GERMAN)
        assertEquals("Eine neue Woche zum Lernen", HeroBuilder.build(german).headline)

        val streak = snapshot(
            locale = Locale.GERMAN,
            currentStreak = 6,
            reviews = listOf(review("2026-06-16T09:00")),
        )
        val card = StreakAtRiskRule().evaluate(streak)
        assertEquals("Halte deine Serie von 6 Tagen am Leben", card?.title)
        assertEquals("Jetzt üben", card?.action?.label)
    }

    @Test
    fun `unsupported language falls back to English`() {
        assertEquals("A fresh week to learn", HeroBuilder.build(snapshot(locale = Locale.ITALIAN)).headline)
    }

    @Test
    fun `parseLocale picks the best supported language and defaults to English`() {
        assertEquals(Locale.ENGLISH, parseLocale(null))
        assertEquals(Locale.ENGLISH, parseLocale("it-IT"))
        assertEquals(Locale.ENGLISH, parseLocale("not a header;;"))
        assertEquals(Locale.GERMAN, parseLocale("de-DE"))
        assertEquals(Locale.GERMAN, parseLocale("it-IT, de-DE;q=0.8, en;q=0.5"))
        assertEquals(Locale.CHINESE, parseLocale("zh-Hans-CN"))
        assertEquals(Locale.forLanguageTag("fa"), parseLocale("fa-IR"))
    }
}
