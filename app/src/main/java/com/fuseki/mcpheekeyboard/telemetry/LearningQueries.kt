package com.fuseki.mcpheekeyboard.telemetry

import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.TextSource
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore.Companion.SESSION_ORIGIN_ORGANIC
import com.fuseki.mcpheekeyboard.ui.KeyCode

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

    val corrections: String =
        """
        SELECT c.kind, c.before_word, c.after_word, c.operation_id, c.target_operation_id,
               c.outcome, c.offered_json, c.chosen_rank, c.ts_ms
        FROM correction_events c LEFT JOIN typing_sessions s ON s.id = c.session_id
        WHERE ((c.before_word IS NOT NULL AND c.after_word IS NOT NULL) OR c.target_operation_id IS NOT NULL)
          AND ${organicSession("s")}
        ORDER BY c.id
        """.trimIndent()

    /**
     * Every letter tap of which it is known what it was meant for, in the order of typing. Its arguments are the painted
     * revisions of the layout (`geometry_id`, as many as [geometries]) and the height of the keyboard: on another
     * revision the keys were elsewhere, and their presses say nothing about the keys of this one.
     */
    fun letterPresses(geometries: Int): String = presses(
        geometries,
        columns = "k.session_id, k.meant_letter, k.canonical_x, k.canonical_y",
        which = "k.event_type = 'tap' AND k.meant_letter IS NOT NULL AND k.canonical_x IS NOT NULL AND k.canonical_y IS NOT NULL",
    ) + "\nORDER BY k.id"

    /** Every press of Space on the same boards. The row of a Space is written before the Space goes in, so it says only where that was. */
    fun spacePresses(geometries: Int): String = presses(
        geometries,
        columns = "k.canonical_x",
        which = "k.event_type = 'boundary' AND k.key_code = ${KeyCode.SPACE} AND k.canonical_x IS NOT NULL",
    )

    /** Where the finger went down comes first (`TouchCalibration.wentDownOnItsKey`), then [columns]. */
    private fun presses(geometries: Int, columns: String, which: String): String =
        """
        SELECT k.key_changed, k.down_x, k.down_y, k.key_center_x, k.key_center_y, k.key_width_px, k.key_height_px,
               $columns
        FROM key_events k LEFT JOIN typing_sessions s ON s.id = k.session_id
        WHERE k.geometry_id IN (${List(geometries) { "?" }.joinToString()}) AND k.height_preset = ?
          AND $which
          AND ${organicSession("s")}
        """.trimIndent()
}
