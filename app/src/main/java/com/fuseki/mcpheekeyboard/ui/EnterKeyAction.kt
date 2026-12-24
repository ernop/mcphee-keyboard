package com.fuseki.mcpheekeyboard.ui

import android.view.inputmethod.EditorInfo
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner

/** What the Enter key does in a field, from the field's editor options and input type. */
enum class EnterKeyAction {
    /** Runs the field's editor action (Send, Go, Search, Next, Done, Previous). */
    EDITOR_ACTION,
    /** Sends an Enter key event: a single-line field that asks for no editor action. */
    KEY_EVENT,
    /** Types a new line. */
    NEWLINE,
    ;

    /** Text typed with a correction of the word before the caret: only a new line is typed. */
    val textAfterCorrection: String get() = if (this == NEWLINE) "\n" else ""

    /** What Enter still does after the check of the word before the caret. */
    enum class Step {
        /** The action runs as planned. */
        RUN,
        /** The new line went in with the correction. */
        TYPED_WITH_CORRECTION,
        /** The field is not known to hold the word or its correction, so nothing is sent or typed into it. */
        HOLD,
    }

    /**
     * [correction] is the correction's outcome, or null when the word was left as typed. An action
     * runs only on a field read back as corrected, unchanged, or one of the two; a refused edit
     * whose read-back is missing may have deleted the word without writing its correction.
     */
    fun stepAfter(correction: TextEditPlanner.ReplacementOutcome?): Step = when (correction) {
        null, TextEditPlanner.ReplacementOutcome.NO_OP -> Step.RUN
        TextEditPlanner.ReplacementOutcome.APPLIED, TextEditPlanner.ReplacementOutcome.AMBIGUOUS ->
            if (this == NEWLINE) Step.TYPED_WITH_CORRECTION else Step.RUN
        // Accepted by the editor but never read back: the new line went in with it, and nothing is sent unread.
        TextEditPlanner.ReplacementOutcome.UNREADABLE ->
            if (this == NEWLINE) Step.TYPED_WITH_CORRECTION else Step.HOLD
        TextEditPlanner.ReplacementOutcome.EDITOR_REJECTED, TextEditPlanner.ReplacementOutcome.MISMATCH -> Step.HOLD
    }

    companion object {
        fun of(imeOptions: Int, inputType: Int): EnterKeyAction {
            val action = imeOptions and EditorInfo.IME_MASK_ACTION
            val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
            val multiLine = (inputType and EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE) != 0
            // Explicit Search/Go/Next/Previous actions execute even if a Search box sets TYPE_TEXT_FLAG_MULTI_LINE (Issue 13).
            val explicitSearchOrNavAction = action == EditorInfo.IME_ACTION_SEARCH ||
                action == EditorInfo.IME_ACTION_GO ||
                action == EditorInfo.IME_ACTION_NEXT ||
                action == EditorInfo.IME_ACTION_PREVIOUS
            return when {
                !noEnterAction && (
                    explicitSearchOrNavAction ||
                        (!multiLine && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED)
                    ) -> EDITOR_ACTION
                !multiLine && noEnterAction -> KEY_EVENT
                else -> NEWLINE
            }
        }
    }
}
