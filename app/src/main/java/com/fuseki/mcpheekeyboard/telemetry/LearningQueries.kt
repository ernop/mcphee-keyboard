package com.fuseki.mcpheekeyboard.telemetry

import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.TextSource
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore.Companion.SESSION_ORIGIN_ORGANIC
import kotlinx.serialization.json.Json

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
     * Every text those sessions stored: each draft, then the session's final text. They are whole
     * fields. Which of their words the keyboard wrote, the only ones that teach, the model tells from
     * the keys and corrections (`PersonalTypingModel.Builder.addKeyEvent`). `entered_text` cannot:
     * it holds pastes too, says nothing where it is unknown, and lacks the text around a word.
     */
    val fieldTexts: String =
        """
        SELECT s.id AS session_id, 0 AS is_final, d.id AS row_id,
               CASE d.trigger WHEN 'session_close' THEN '${TextSource.LEGACY_SESSION_CLOSE_DRAFT}' ELSE '${TextSource.DRAFT_COMMIT}' END AS source,
               d.text, CASE d.trigger WHEN 'session_close' THEN s.message_id ELSE d.message_id END AS message_id,
               s.input_type, s.auto_cap_enabled, s.qwerty_design
        FROM draft_commits d JOIN typing_sessions s ON s.id = d.session_id
        WHERE length(d.text) > 0
          AND ${organicSession("s")}
        UNION ALL
        SELECT s.id, 1, s.id, '${TextSource.SESSION_FINAL_TEXT}',
               s.final_text, s.message_id,
               s.input_type, s.auto_cap_enabled, s.qwerty_design
        FROM typing_sessions s
        WHERE length(s.final_text) > 0
          AND ${organicSession("s")}
        ORDER BY session_id, is_final, row_id
        """.trimIndent()

    /** What the keyboard wrote into those fields other than by single presses, in the order written ([addWrittenText]). */
    val writtenTexts: String =
        """
        SELECT c.session_id, c.kind, c.after_word, c.words_in_doubt, c.context_before, c.context_after
        FROM correction_events c JOIN typing_sessions s ON s.id = c.session_id
        WHERE c.after_word IS NOT NULL
          AND COALESCE(c.outcome, 'applied') = 'applied'
          AND c.kind IN (${PersonalTypingModel.WRITTEN_KINDS.joinToString { "'$it'" }})
          AND ${organicSession("s")}
        ORDER BY c.id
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
}

/** Hands a row of [LearningQueries.writtenTexts] to the model; [column] gives the value of a column by its name. */
internal fun PersonalTypingModel.Builder.addWrittenText(column: (String) -> String?) {
    val sessionId = column("session_id")!!.toLong()
    val text = column("after_word")!!
    if (column("kind") != PersonalTypingModel.DICTATED_KIND) return addWrite(sessionId, text)
    addDictation(
        sessionId,
        text,
        // Rows of builds before v11 do not say.
        inDoubt = column("words_in_doubt")?.let { Json.decodeFromString<List<Int>>(it) }.orEmpty(),
        before = column("context_before"),
        after = column("context_after"),
    )
}
