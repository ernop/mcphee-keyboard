package com.fuseki.mcpheekeyboard.telemetry

import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.TextSource
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore.Companion.SESSION_ORIGIN_ORGANIC

/**
 * What calibration, statistics and the personal model read from the recordings: what the user did in
 * ordinary fields of other apps. Plain SQL, which `scripts/test_learning_queries.py` runs in real SQLite.
 */
internal class LearningQueries(private val ownPackage: String) {

    /**
     * Condition: the session in [alias] is ordinary typing in another app. Before v8 every session
     * was migrated to organic, this app's own playground included, so the recorded package tells
     * those apart; a session with no recorded package stays organic. Before v9 number fields were
     * recorded too; codes and card numbers are not to be learned.
     */
    fun organicSession(alias: String): String =
        "(COALESCE($alias.session_origin, '$SESSION_ORIGIN_ORGANIC') = '$SESSION_ORIGIN_ORGANIC'" +
            " AND COALESCE($alias.app_package, '') != '$ownPackage'" +
            " AND COALESCE($alias.input_type, 0) & 15 NOT IN (${FieldPolicy.NUMBER_CLASSES.joinToString()}))"

    /**
     * Condition: the session `s` is from before v9, which did not say what was entered, and the
     * keyboard put in at least as many characters as [text] has, blanks aside. A swiped word is its
     * key event's label; every other correction adds what it made the text longer.
     */
    private fun typedBeforeV9(text: String): String =
        "COALESCE(s.schema_version, 0) < 9 AND length(replace(replace($text, ' ', ''), char(10), '')) <= (" +
            "SELECT TOTAL(length(trim(k.key_label))) FROM key_events k" +
            " WHERE k.session_id = s.id AND k.event_type IN ('tap', 'boundary', 'long_press', 'swipe')) + (" +
            "SELECT TOTAL(MAX(0, length(replace(COALESCE(c.after_word, ''), ' ', ''))" +
            " - length(replace(COALESCE(c.before_word, ''), ' ', '')))) FROM correction_events c" +
            " WHERE c.session_id = s.id AND c.kind != 'swipe_commit')"

    /** Every text the user entered, a row for [learn] each. A session's drafts come before its final text. */
    val enteredTexts: String =
        """
        SELECT s.id AS session_id, 0 AS is_final, 0 AS row_id, NULL AS source, s.entered_text AS text,
               NULL AS message_id, s.input_type, s.auto_cap_enabled
        FROM typing_sessions s
        WHERE length(s.entered_text) > 0
          AND ${organicSession("s")}
        UNION ALL
        SELECT s.id, 0, d.id,
               CASE d.trigger WHEN 'session_close' THEN '${TextSource.LEGACY_SESSION_CLOSE_DRAFT}' ELSE '${TextSource.DRAFT_COMMIT}' END, d.text,
               CASE d.trigger WHEN 'session_close' THEN s.message_id ELSE d.message_id END, s.input_type, s.auto_cap_enabled
        FROM draft_commits d JOIN typing_sessions s ON s.id = d.session_id
        WHERE length(d.text) > 0
          AND ${organicSession("s")}
          AND ${typedBeforeV9("d.text")}
        UNION ALL
        SELECT s.id, 1, s.id, '${TextSource.SESSION_FINAL_TEXT}', s.final_text,
               s.message_id, s.input_type, s.auto_cap_enabled
        FROM typing_sessions s
        WHERE length(s.final_text) > 0
          AND ${organicSession("s")}
          AND ${typedBeforeV9("s.final_text")}
        ORDER BY session_id, is_final, row_id
        """.trimIndent()

    val corrections: String =
        """
        SELECT c.kind, c.before_word, c.after_word, c.operation_id, c.target_operation_id,
               c.outcome, c.offered_json, c.chosen_rank, c.ts_ms
        FROM correction_events c LEFT JOIN typing_sessions s ON s.id = c.session_id
        WHERE ((c.before_word IS NOT NULL AND c.after_word IS NOT NULL) OR c.target_operation_id IS NOT NULL)
          AND ${organicSession("s")}
        ORDER BY c.id
        """.trimIndent()

    companion object {
        /** Teaches [into] one row of [enteredTexts]; [source] is null for an `entered_text`. */
        fun learn(
            into: PersonalTypingModel.Builder,
            sessionId: Long,
            source: TextSource?,
            text: String,
            messageId: String?,
            fieldCaps: PersonalTypingModel.FieldCaps,
        ) {
            if (source != null) {
                into.addSessionText(text, sessionId, source, messageId, fieldCaps)
            } else {
                // A piece per line ([EnteredText]): words of different pieces were never next to each other.
                text.lineSequence().forEach { into.addSessionText(it, sessionId, fieldCaps = fieldCaps) }
            }
        }
    }
}
