package com.fuseki.mcpheekeyboard.telemetry

import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.TextSource
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore.Companion.SESSION_ORIGIN_ORGANIC
import com.fuseki.mcpheekeyboard.ui.AimLearning
import com.fuseki.mcpheekeyboard.ui.KeyCode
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
               c.outcome, c.offered_json, c.chosen_rank, c.ts_ms, c.session_id
        FROM correction_events c LEFT JOIN typing_sessions s ON s.id = c.session_id
        WHERE ((c.before_word IS NOT NULL AND c.after_word IS NOT NULL) OR c.target_operation_id IS NOT NULL)
          AND ${organicSession("s")}
        ORDER BY c.id
        """.trimIndent()

    /**
     * Condition: the recorded press in [alias] went down on the key that it typed. A finger that slid over from the
     * key beside it went down where that one is, and says nothing about the key it ended on. Recorded as
     * `key_changed` from v9 on; for an older press only a touch-down inside the drawn box of its key shows it.
     */
    private fun wentDownOnItsKey(alias: String): String =
        "CASE WHEN $alias.key_changed IS NOT NULL THEN $alias.key_changed = 0" +
            " ELSE abs($alias.down_x - $alias.key_center_x) <= $alias.key_width_px / 2" +
            " AND abs($alias.down_y - $alias.key_center_y) <= $alias.key_height_px / 2 END"

    /**
     * The letter taps that the aim points are learned from, in the order of typing: of the taps whose meant letter is
     * known, the newest ones of each letter that can still count. Its arguments are the painted revisions of the
     * layout (`geometry_id`, as many as [geometries]) and the height of the keyboard: on another revision the keys were
     * elsewhere, and their presses say nothing about the keys of this one. An index leads to each letter's newest
     * taps, so it takes no longer when there are more older ones.
     */
    fun letterPresses(geometries: Int): String =
        """
        WITH board(geometry_id) AS (VALUES ${List(geometries) { "(?)" }.joinToString()}),
             letter(meant) AS (VALUES ${('a'..'z').joinToString { "('$it')" }})
        SELECT k.session_id, k.meant_letter, k.canonical_x, k.canonical_y
        FROM board CROSS JOIN letter CROSS JOIN key_events k ON k.id IN (
            SELECT p.id
            FROM key_events p LEFT JOIN typing_sessions s ON s.id = p.session_id
            WHERE p.geometry_id = board.geometry_id AND p.height_preset = ? AND p.event_type = 'tap'
              AND p.meant_letter = letter.meant AND p.canonical_x IS NOT NULL AND p.canonical_y IS NOT NULL
              AND ${wentDownOnItsKey("p")}
              AND ${organicSession("s")}
            ORDER BY p.id DESC
            LIMIT ${AimLearning.PRESSES_THAT_COUNT}
        )
        ORDER BY k.id
        """.trimIndent()

    /**
     * How many presses of Space there are on the same boards, the sum of their places across and that of the squares.
     * The row of a Space is written before the Space goes in, so it says only where that was.
     */
    fun spacePresses(geometries: Int): String =
        """
        SELECT count(*), total(k.canonical_x), total(k.canonical_x * k.canonical_x)
        FROM key_events k LEFT JOIN typing_sessions s ON s.id = k.session_id
        WHERE k.geometry_id IN (${List(geometries) { "?" }.joinToString()}) AND k.height_preset = ?
          AND k.event_type = 'boundary' AND k.key_code = ${KeyCode.SPACE} AND k.canonical_x IS NOT NULL
          AND ${wentDownOnItsKey("k")}
          AND ${organicSession("s")}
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
