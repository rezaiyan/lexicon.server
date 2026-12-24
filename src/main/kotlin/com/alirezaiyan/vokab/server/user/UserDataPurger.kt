package com.alirezaiyan.vokab.server.user

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component

/**
 * Erases every row a user owns, ahead of deleting the `users` row itself.
 *
 * Deliberately explicit: production foreign keys are mostly `NO ACTION` (they drifted from the
 * `ON DELETE CASCADE` in the migrations), and `notification_log` has no FK at all, so nothing here
 * relies on cascades. Statements run children-before-parents in one set-based query per table,
 * inside the caller's transaction.
 *
 * Kept on purpose: `app_events` (anonymous product analytics) and `audit_log` (the deletion record
 * itself). `email_log` and `ai_usage` rows are detached (`user_id = NULL`), matching their `ON DELETE SET NULL`.
 *
 * Adding a table with a `user_id` column? Add it here, or account deletion fails on its FK.
 */
@Component
class UserDataPurger(private val jdbc: NamedParameterJdbcTemplate) {

    /** Returns the number of affected rows per table, in execution order. */
    fun purge(userId: Long): Map<String, Int> {
        val params = mapOf("userId" to userId)
        return STATEMENTS.associate { (table, sql) -> table to jdbc.update(sql, params) }
    }

    companion object {
        internal val STATEMENTS: List<Pair<String, String>> = listOf(
            "word_tags" to """
                DELETE FROM word_tags
                WHERE word_id IN (SELECT id FROM words WHERE user_id = :userId)
                   OR tag_id IN (SELECT id FROM tags WHERE user_id = :userId)
            """.trimIndent(),
            "review_events" to "DELETE FROM review_events WHERE user_id = :userId",
            "study_sessions" to "DELETE FROM study_sessions WHERE user_id = :userId",
            "words" to "DELETE FROM words WHERE user_id = :userId",
            "deleted_words" to "DELETE FROM deleted_words WHERE user_id = :userId",
            "shared_word_lists" to "DELETE FROM shared_word_lists WHERE user_id = :userId",
            "tags" to "DELETE FROM tags WHERE user_id = :userId",
            "word_rush_games" to "DELETE FROM word_rush_games WHERE user_id = :userId",
            "listening_session_words" to "DELETE FROM listening_session_words WHERE user_id = :userId",
            "listening_sessions" to "DELETE FROM listening_sessions WHERE user_id = :userId",
            // Turns go with their session (ON DELETE CASCADE)
            "conversation_sessions" to "DELETE FROM conversation_sessions WHERE user_id = :userId",
            "conversation_start_leases" to "DELETE FROM conversation_start_leases WHERE user_id = :userId",
            "conversation_learner_memory" to "DELETE FROM conversation_learner_memory WHERE user_id = :userId",
            // support_messages go with their thread (ON DELETE CASCADE)
            "support_threads" to "DELETE FROM support_threads WHERE user_id = :userId",
            "refresh_tokens" to "DELETE FROM refresh_tokens WHERE user_id = :userId",
            "passkeys" to "DELETE FROM passkeys WHERE user_id = :userId",
            "push_tokens" to "DELETE FROM push_tokens WHERE user_id = :userId",
            "daily_insights" to "DELETE FROM daily_insights WHERE user_id = :userId",
            "daily_activities" to "DELETE FROM daily_activities WHERE user_id = :userId",
            "subscriptions" to "DELETE FROM subscriptions WHERE user_id = :userId",
            "paid_requests" to "DELETE FROM paid_requests WHERE user_id = :userId",
            "credit_holds" to "DELETE FROM credit_holds WHERE user_id = :userId",
            "credit_transactions" to "DELETE FROM credit_transactions WHERE user_id = :userId",
            "credit_wallets" to "DELETE FROM credit_wallets WHERE user_id = :userId",
            "invites" to "DELETE FROM invites WHERE user_id = :userId OR inviter_id = :userId",
            "invite_codes" to "DELETE FROM invite_codes WHERE user_id = :userId",
            "user_settings" to "DELETE FROM user_settings WHERE user_id = :userId",
            "user_platforms" to "DELETE FROM user_platforms WHERE user_id = :userId",
            "notification_schedule" to "DELETE FROM notification_schedule WHERE user_id = :userId",
            "comeback_rescue" to "DELETE FROM comeback_rescue WHERE user_id = :userId",
            "rescue_copy_rating" to """
                DELETE FROM rescue_copy_rating
                WHERE preview_id IN (SELECT id FROM rescue_preview WHERE user_id = :userId)
            """.trimIndent(),
            "rescue_preview" to "DELETE FROM rescue_preview WHERE user_id = :userId",
            "notification_log" to "DELETE FROM notification_log WHERE user_id = :userId",
            "email_subscriptions" to "DELETE FROM email_subscriptions WHERE user_id = :userId",
            "email_log" to "UPDATE email_log SET user_id = NULL WHERE user_id = :userId",
            // Cost records stay for the totals, no longer tied to anyone
            "ai_usage" to "UPDATE ai_usage SET user_id = NULL WHERE user_id = :userId",
            // MCP grants: keyed by principal_name (the user id as text), no FK to users
            "oauth2_authorization" to
                "DELETE FROM oauth2_authorization WHERE principal_name = CAST(:userId AS varchar)",
            "oauth2_authorization_consent" to
                "DELETE FROM oauth2_authorization_consent WHERE principal_name = CAST(:userId AS varchar)",
        )
    }
}
