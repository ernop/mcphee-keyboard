package com.fuseki.mcpheekeyboard.mcphee

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementOutcome
import com.fuseki.mcpheekeyboard.suggest.ActiveWordSlice
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer

/**
 * The key that ends the word before the caret. Which word was meant is worked out and written in the
 * same way for each of them; this is where they differ.
 */
internal sealed interface WordEnd {
    /** The character the key stands for: words are scored, and capitals and layers follow, by it. */
    val boundary: String

    /**
     * Whether the key may change a word with these [presses] ([TapStreamBuffer.pressesOf]) in a field with
     * [policy]. The word is [undecided] when its letters may only name keys.
     */
    fun mayChangeWord(policy: FieldPolicy, presses: List<TapStreamBuffer.Entry>, undecided: Boolean): Boolean

    /** Whether the key puts [boundary] into the text, so that a word the caret is in ends before it. */
    val partsText: Boolean

    /**
     * The word that the key ends where [found] is at the caret, with the [presses] of its letters before the caret.
     * Directly in front of another word that is the part before the caret, if every letter of it was typed here; a word
     * that was there before, swiped or pasted is parted as it stands (`better|Please`). Null for none.
     */
    fun wordBefore(found: ActiveWordSlice, presses: List<TapStreamBuffer.Entry>): ActiveWordSlice? = when {
        !found.isMidWord -> found
        partsText && presses.all { it.typed } ->
            found.copy(word = found.word.take(found.charsBeforeCursor), charsAfterCursor = 0)
        else -> null
    }

    /** What goes into the field in place of the typed word when [word] was meant. */
    fun written(word: String): String

    /** Whether Backspace right after the key gives the typed word back. */
    val canBeTakenBack: Boolean

    /** Space or a mark. It goes into the field in one edit with the word. */
    data class Typed(override val boundary: String) : WordEnd {
        override fun mayChangeWord(policy: FieldPolicy, presses: List<TapStreamBuffer.Entry>, undecided: Boolean) =
            policy.allowAutoCorrect
        override val partsText get() = true
        override fun written(word: String) = word + boundary
        override val canBeTakenBack get() = true
    }

    /** Enter. It acts on what the field shows, so the word goes in first, by itself. */
    enum class Enter : WordEnd {
        /** Performs the field's action: Send, Search, Go, Next, Previous or Done. */
        ACTION,

        /** Presses the Enter key, in a single-line field that wants no action for it. */
        KEY,

        /** Puts in a line break: exactly that text, which web pages and some apps take for the Enter key. */
        LINE_BREAK,
        ;

        override val boundary get() = "\n"

        override val partsText get() = this == LINE_BREAK

        /**
         * Only a word with a letter typed here can hold a slip. One that was picked, swiped, dictated, pasted or
         * put in from a saved text, was there before or was filled in by the app stays.
         *
         * Space can change a word of an address or in a private field, where it is seen and can be taken
         * back. Enter opens or sends it at once, so there it leaves the letters typed, unless they only name
         * keys and still have to become a word.
         */
        override fun mayChangeWord(policy: FieldPolicy, presses: List<TapStreamBuffer.Entry>, undecided: Boolean) =
            policy.allowAutoCorrect && presses.any { it.typed } &&
                (undecided || !(policy.isUriOrEmailField || policy.isIncognitoField))

        override fun written(word: String) = word

        /** What was sent cannot be taken back. */
        override val canBeTakenBack get() = this == LINE_BREAK

        /**
         * Whether Enter still acts once the editor has answered the [change] of the word from [typed] to [meant]. It
         * never acts on half a word, which a mismatch may have left. A change that could not be read back may have
         * done so too, also a refused one, so what [shown] reads before the caret now decides. An app that gives no
         * answer begins its input anew, and Enter waits for that.
         */
        fun actsAfter(change: ReplacementOutcome, typed: String, meant: String, shown: (length: Int) -> String?): Boolean =
            when (change) {
                ReplacementOutcome.APPLIED, ReplacementOutcome.AMBIGUOUS, ReplacementOutcome.NO_OP -> true
                ReplacementOutcome.UNREADABLE, ReplacementOutcome.EDITOR_REJECTED -> {
                    val now = shown(maxOf(typed.length, meant.length))
                    now == null || now.endsWith(meant, ignoreCase = true) || now.endsWith(typed, ignoreCase = true)
                }
                ReplacementOutcome.MISMATCH -> false
            }

        companion object {
            /** What Enter does in a field with these `EditorInfo` values. */
            fun of(imeOptions: Int, inputType: Int): Enter {
                val action = imeOptions and EditorInfo.IME_MASK_ACTION
                val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                val multiLine = (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
                // Explicit Search/Go/Next/Previous actions execute even if a Search box sets TYPE_TEXT_FLAG_MULTI_LINE (Issue 13).
                val explicitSearchOrNavAction = action == EditorInfo.IME_ACTION_SEARCH ||
                    action == EditorInfo.IME_ACTION_GO ||
                    action == EditorInfo.IME_ACTION_NEXT ||
                    action == EditorInfo.IME_ACTION_PREVIOUS
                val hasAction = action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
                return when {
                    !noEnterAction && (explicitSearchOrNavAction || (!multiLine && hasAction)) -> ACTION
                    !multiLine && noEnterAction -> KEY
                    else -> LINE_BREAK
                }
            }
        }
    }
}
