package com.fuseki.mcpheekeyboard.mcphee

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementOutcome
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer

/**
 * The key that ends the word before the caret. Which word was meant is worked out and written in the
 * same way for each of them; this is where they differ.
 */
internal sealed interface WordEnd {
    /** The character the key stands for: words are scored, and capitals and layers follow, by it. */
    val boundary: String

    /** Whether the key may change the word before it in a field with [policy]. */
    fun mayChangeWordIn(policy: FieldPolicy): Boolean

    /**
     * Whether the key may change a word with these [presses] ([TapStreamBuffer.pressesOf]), which is
     * [undecided] when its letters may only name keys.
     */
    fun mayChangeWord(presses: List<TapStreamBuffer.Entry>, undecided: Boolean): Boolean

    /** What goes into the field in place of the typed word when [word] was meant. */
    fun written(word: String): String

    /** Whether Backspace right after the key gives the typed word back. */
    val canBeTakenBack: Boolean

    /** Whether the typed word can be put back in front of it as well, which writes [boundary] a second time. */
    val canBeWrittenAgain: Boolean

    /** Space or a mark. It goes into the field in one edit with the word. */
    data class Typed(override val boundary: String) : WordEnd {
        override fun mayChangeWordIn(policy: FieldPolicy) = policy.allowAutoCorrect
        override fun mayChangeWord(presses: List<TapStreamBuffer.Entry>, undecided: Boolean) = true
        override fun written(word: String) = word + boundary
        override val canBeTakenBack get() = true
        override val canBeWrittenAgain get() = true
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

        /**
         * Space can change a word of an address or in a private field, where it is seen and can be taken
         * back. Enter opens or sends it at once, so there it leaves the word as typed.
         */
        override fun mayChangeWordIn(policy: FieldPolicy) =
            policy.allowAutoCorrect && !policy.isUriOrEmailField && !policy.isIncognitoField

        /**
         * Only a word with a letter typed here can hold a slip. One that was picked, swiped, dictated or
         * pasted, was there before or was filled in by the app stays. Letters that may only name keys still
         * have to become a word.
         */
        override fun mayChangeWord(presses: List<TapStreamBuffer.Entry>, undecided: Boolean) =
            undecided || presses.any { it.isKnown && !it.whole }

        override fun written(word: String) = word

        /** What was sent cannot be taken back. */
        override val canBeTakenBack get() = this == LINE_BREAK

        /** Where a line break counts as the Enter key, a second one could send the text. */
        override val canBeWrittenAgain get() = false

        /**
         * Whether Enter still acts once the editor has answered the [change] of the word. A refused or
         * ignored change leaves the typed word whole; after a mismatch the field may show half a word.
         */
        fun actsAfter(change: ReplacementOutcome) = change != ReplacementOutcome.MISMATCH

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
