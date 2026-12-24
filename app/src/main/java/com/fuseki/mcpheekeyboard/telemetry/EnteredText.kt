package com.fuseki.mcpheekeyboard.telemetry

import com.fuseki.mcpheekeyboard.mcphee.EditMeter
import com.fuseki.mcpheekeyboard.mcphee.EditMeter.Mark
import com.fuseki.mcpheekeyboard.mcphee.isVisible
import com.fuseki.mcpheekeyboard.mcphee.visibleCount

/** The field as one read showed it. */
internal data class FieldReading(
    val text: String,
    /** Where [text] begins in the field. */
    val offset: Int,
    val selectionStart: Int,
    val selectionEnd: Int,
    /** The read was proven to show the whole field. */
    val whole: Boolean,
    /** What the keyboard had sent when the read began, and when it was answered. */
    val asked: Mark,
    val answered: Mark,
)

/** What `typing_sessions` says about the entered text: [text] is null when [basis] gives the reason. */
data class SessionEntry(val text: String?, val startLength: Int?, val basis: String) {
    companion object {
        fun unknown(reason: String, startLength: Int? = null) = SessionEntry(null, startLength, "unknown:$reason")
    }
}

/**
 * Tells what the user put into a field during one session from the text that was there before and
 * the text the app wrote, and notices when the app takes a message out of the field.
 *
 * The field is read after every change. Between two readings one stretch of its text changed: the
 * user's work when the keyboard sent at least that many characters in the meantime, the app's when
 * it sent none. Where neither explains it, the session's entered text is unknown, never guessed.
 * Text that reached the field without the keyboard, such as the app's own paste menu, is not counted.
 */
internal class EnteredText(private val startedAt: Mark) {

    /** [marks] has one character per character of [text], saying whether the user entered it. */
    private data class Content(
        val text: String,
        val marks: String,
        /** What the user entered in messages that have left the field, and the last of these, whole. */
        val leftPieces: List<String> = emptyList(),
        val lastMessage: String? = null,
    )

    private class Taken(val from: Content, val byApp: Boolean)

    private var content: Content? = null
    private var last: FieldReading? = null
    private var startLength: Int? = null
    private var unknown: String? = null

    /** The last change that took text out, until the next change: putting it back restores what it was. */
    private var taken: Taken? = null

    /** Edits that may still show up: an app can apply one after answering the read that follows it. */
    private var late = Mark()

    /** Visible characters that should have shown since the last reading with a change, and did not. */
    private var unseen = 0L

    val text: String? get() = content?.text
    val lastMessage: String? get() = content?.lastMessage
    val begun: Boolean get() = content != null

    /** Whether the last reading was asked after everything the keyboard has sent. */
    fun isCurrent(now: Mark): Boolean = last?.asked == now

    /**
     * The keyboard's Undo gives [text] back. A text that this session did not see taken out is from an earlier one,
     * and nothing of it was entered in this one.
     */
    fun onUndo(text: String) {
        if (taken?.from?.text != text) taken = content?.let { Taken(it.copy(text = text, marks = theirs(text)), byApp = false) }
    }

    /** Takes in the next reading; returns the message that left the field through the app, if one did. */
    fun observe(now: FieldReading): String? {
        val before = content
        val previous = last
        last = now
        if (before == null || previous == null) {
            if ((now.answered - startedAt).edits > 0L) unknown = "start_not_seen" else if (now.whole) startLength = now.text.length
            content = Content(now.text, theirs(now.text))
            return null
        }
        val sent = now.answered - previous.answered
        val due = dueBy(now, previous)
        if (now.offset != previous.offset) {
            doubt("part_of_field")
            content = before.copy(text = now.text, marks = theirs(now.text))
            late = Mark()
            taken = null
            return null
        }
        if (now.text == before.text) {
            late = sent
            // What was typed and deleted again changes nothing.
            unseen += (due.sure - due.removed).coerceAtLeast(0L)
            return null
        }

        val budget = sent + late
        val atCaret = changeOf(before.text, previous, now)
        val put = atCaret.inserted.visibleCount()
        val byUser = put <= budget.inserted && (put > 0L || budget.edits > 0L)
        val change = if (byUser) atCaret else TextChange.betweenWords(before.text, now.text)
        val outByApp = change.removed.visibleCount() > removable(now, previous, put)

        // Undo, or a message the app gave back. After a send, the same words typed again are new ones.
        val back = taken?.takeIf { it.from.text == now.text && !(it.byApp && byUser) }?.from
        taken = if (change.removed.isNotBlank()) Taken(before, outByApp) else null
        val left = back == null && outByApp && messageLeft(before, change, now.text, budget)
        content = when {
            back != null -> back
            left -> {
                if (unseen + due.sure > now.text.visibleCount() || due.removed > 0L) doubt("last_edits_not_seen")
                Content(
                    text = now.text,
                    marks = if (now.text.visibleCount() <= budget.inserted) ours(now.text) else theirs(now.text),
                    leftPieces = before.leftPieces + piecesOf(before),
                    lastMessage = before.text,
                )
            }
            else -> {
                val kept = marksWhereOnlyBlanksChanged(before, change)
                if (kept == null) reasonForDoubt(before, change, byUser, typing = sent.inserted + due.inserted > 0L)?.let(::doubt)
                before.copy(
                    text = now.text,
                    marks = before.marks.take(change.prefixLen) +
                        (kept ?: if (byUser) ours(change.inserted) else theirs(change.inserted)) +
                        before.marks.takeLast(change.suffixLen),
                )
            }
        }
        // Letters due by now that do not show were deleted again, which took that many of the deletions.
        val deletedAgain = (due.sure - change.inserted.visibleCount()).coerceAtLeast(0L)
        val duringRead = now.answered - now.asked
        // What an edit of unknown size put in is not told from the letters sent before the read, which show too.
        val sizeUnknown = (sent - duringRead).run { maxOf(inserted, removed) } >= EditMeter.ANY_AMOUNT
        late = if (sizeUnknown) duringRead else Mark(
            edits = overdue(budget.edits - 1, sent.edits),
            inserted = overdue(budget.inserted - change.inserted.visibleCount(), sent.inserted),
            removed = overdue(budget.removed - change.removed.length - deletedAgain, sent.removed),
            sure = overdue(budget.sure - change.inserted.visibleCount(), sent.sure),
        )
        unseen = 0L
        return before.text.takeIf { left }
    }

    /** What to store for the session. [now]: everything the keyboard has sent. */
    fun end(now: Mark): SessionEntry {
        val held = content
        val seen = last?.asked ?: startedAt
        val reason = when {
            now.edits == startedAt.edits -> null
            held == null -> "field_not_readable"
            unknown != null -> unknown
            unseen > 0L || now.inserted != seen.inserted || now.removed != seen.removed -> "last_edits_not_seen"
            else -> null
        }
        if (reason != null) return SessionEntry.unknown(reason, startLength)
        val pieces = held?.let { it.leftPieces + piecesOf(it) }.orEmpty()
        return SessionEntry(pieces.joinToString("\n"), startLength, "measured")
    }

    /**
     * The edits that [now] is the first reading to show for certain: those sent since [previous], and
     * those sent while it was under way, as far as they were not needed to explain what it showed.
     */
    private fun dueBy(now: FieldReading, previous: FieldReading): Mark {
        val during = previous.answered - previous.asked
        val since = now.asked - previous.answered
        return since + Mark(
            inserted = minOf(late.inserted, during.inserted),
            removed = minOf(late.removed, during.removed),
            sure = minOf(late.sure, during.sure),
        )
    }

    /** How much of the text in [previous] the keyboard can have taken out; [put] is what [now] shows in its place. */
    private fun removable(now: FieldReading, previous: FieldReading, put: Long): Long {
        val since = now.asked - previous.answered
        // One deletion can take a whole mention.
        if (since.removed > 0L) return EditMeter.ANY_AMOUNT
        // Late letters that do not show were deleted again, and that much of the late deletions went to them.
        val lateShown = (put - since.sure).coerceAtLeast(0L)
        val deletedAgain = (late.sure - lateShown).coerceAtLeast(0L)
        return (late.removed - deletedAgain).coerceAtLeast(0L) + (now.answered - now.asked).removed
    }

    /**
     * The app took text out: a message left when nothing of it stayed, when what is there now can
     * have been typed since, or when all the user had entered is gone and only the app's own text stays.
     */
    private fun messageLeft(before: Content, change: TextChange, text: String, budget: Mark): Boolean {
        val visible = text.visibleCount()
        val put = change.inserted.visibleCount()
        val keptOurs = OURS in before.marks.take(change.prefixLen) || OURS in before.marks.takeLast(change.suffixLen)
        return visible == put || visible <= budget.inserted || (put == 0L && OURS in before.marks && !keptOurs)
    }

    /**
     * The marks of [change]'s new text when words only moved closer or further apart, as with the Spaces button: each
     * character keeps its own, and a blank goes with the character before it. Null where other characters changed.
     */
    private fun marksWhereOnlyBlanksChanged(before: Content, change: TextChange): String? {
        val shown = change.removed.indices.filter { change.removed[it].isVisible() }
        val same = change.inserted.filter { it.isVisible() } == change.removed.filter { it.isVisible() }
        if (shown.isEmpty() || !same) return null
        var at = 0
        return change.inserted.map { c ->
            val of = if (c.isVisible()) at++ else maxOf(at - 1, 0)
            before.marks[change.prefixLen + shown[of]]
        }.joinToString("")
    }

    /** Why the entered text can no longer be told apart after [change], which can hold letters [typing] put in; null when it can. */
    private fun reasonForDoubt(before: Content, change: TextChange, byUser: Boolean, typing: Boolean): String? {
        val removedMarks = before.marks.substring(change.prefixLen, before.marks.length - change.suffixLen)
        val put = change.inserted.isNotBlank()
        if (byUser) {
            // One word over the same word was typed; several at once, some of them there before, are a rewrite.
            val words = wordsOf(change.inserted)
            val wereThere = runs(change.removed, removedMarks, THEIRS).flatMap(::wordsOf)
            return if (words.size > 1 && words.any { it in wereThere }) "not_separable" else null
        }
        if (put && typing) return "not_separable"
        val replacedOurs = put && runs(change.removed, removedMarks, OURS).any { it.isNotBlank() }
        val insideOurWord = isOurLetter(before, change.prefixLen - 1) &&
            isOurLetter(before, before.text.length - change.suffixLen)
        return if (replacedOurs || insideOurWord) "app_changed_text" else null
    }

    private fun isOurLetter(content: Content, at: Int): Boolean =
        at in content.text.indices && content.marks[at] == OURS && content.text[at].isLetterOrDigit()

    /** The first reason stays: later changes build on a text already in doubt. */
    private fun doubt(reason: String) {
        unknown = unknown ?: reason
    }

    /** An edit shows in the first or the second reading after it; [over] was not needed to explain the first. */
    private fun overdue(over: Long, sent: Long): Long = over.coerceIn(0L, sent)

    /** Line breaks at a piece's ends are left out: some editors add one before the first word themselves. */
    private fun piecesOf(content: Content): List<String> =
        runs(content.text, content.marks, OURS).filter { it.isNotBlank() }.map { it.trim('\n') }

    private companion object {
        const val OURS = '+'
        const val THEIRS = '.'

        fun ours(text: String) = OURS.toString().repeat(text.length)
        fun theirs(text: String) = THEIRS.toString().repeat(text.length)

        /** What replaced the selection when the text around it stayed, else the smallest change at the caret. */
        fun changeOf(old: String, previous: FieldReading, now: FieldReading): TextChange {
            val from = minOf(previous.selectionStart, previous.selectionEnd)
            val to = maxOf(previous.selectionStart, previous.selectionEnd)
            val new = now.text
            if (from in 0 until to && to <= old.length && new.length >= old.length - (to - from) &&
                new.startsWith(old.substring(0, from)) && new.endsWith(old.substring(to))
            ) {
                return TextChange(
                    prefixLen = from,
                    suffixLen = old.length - to,
                    removed = old.substring(from, to),
                    inserted = new.substring(from, new.length - (old.length - to)),
                )
            }
            return TextChange.between(old, new, maxOf(now.selectionStart, now.selectionEnd))
        }

        /** The stretches of [text] whose characters are all marked [mark]. */
        fun runs(text: String, marks: String, mark: Char): List<String> {
            val found = ArrayList<String>()
            var start = -1
            for (i in 0..text.length) {
                val inside = i < text.length && marks[i] == mark
                if (inside && start < 0) start = i
                if (!inside && start >= 0) {
                    found += text.substring(start, i)
                    start = -1
                }
            }
            return found
        }

        fun wordsOf(text: String): List<String> =
            text.lowercase().split { !it.isLetterOrDigit() }

        private inline fun String.split(separates: (Char) -> Boolean): List<String> {
            val words = ArrayList<String>()
            var start = 0
            for (i in 0..length) {
                if (i == length || separates(this[i])) {
                    if (i > start) words += substring(start, i)
                    start = i + 1
                }
            }
            return words
        }
    }
}
