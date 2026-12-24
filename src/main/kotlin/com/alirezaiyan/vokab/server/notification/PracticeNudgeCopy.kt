package com.alirezaiyan.vokab.server.notification

import com.alirezaiyan.vokab.server.analytics.PracticeHistory
import com.alirezaiyan.vokab.server.notification.NotificationTypeSelector.NotificationType
import java.time.Instant

/**
 * Copy for a Word Rush or Listening nudge: a challenge for a learner who already uses the mode,
 * an introduction otherwise. No deep link, the tap just opens the app. Neither mode counts toward
 * the streak, so the copy never promises it does. [history] is null when it couldn't be loaded.
 */
internal fun practiceNudgePayload(
    type: NotificationType,
    history: PracticeHistory?,
    now: Instant,
    texts: PushTexts,
): NotificationPayload {
    val bestScore = history?.bestWordRushScore ?: 0
    val key = when (type) {
        NotificationType.WORD_RUSH ->
            if (PracticeNudgePolicy.isRegular(history?.lastWordRushAt, now) && bestScore > 0) {
                "rush.best"
            } else {
                "rush.new"
            }
        NotificationType.LISTENING ->
            if (PracticeNudgePolicy.isRegular(history?.lastListeningAt, now)) "listen.back" else "listen.new"
        else -> error("Not a practice nudge: $type")
    }
    val data = mapOf("type" to type.name.lowercase())
    return NotificationPayload(texts["$key.title", bestScore], texts["$key.body"], data, type)
}
