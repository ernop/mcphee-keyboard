package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementExpectation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplacementPiecesTest {

    private fun edit(field: String, deleted: String, inserted: String) =
        ReplacementExpectation.atCaret(field, isFieldStart = true, deleted = deleted, inserted = inserted)

    /** Chrome's address bar just after the app started: what comes into the empty bar in one piece is trimmed. */
    private fun inAnAddressBar(field: String, deleted: String, inserted: String): String {
        val edit = edit(field, deleted, inserted)
        return edit.pieces.fold(field.dropLast(edit.deletedBefore.length)) { bar, piece ->
            if (bar.isEmpty()) piece.trim() else bar + piece
        }
    }

    @Test
    fun theSpaceBehindACorrectedWordStaysInAnAddressBar() {
        assertEquals("river ", inAnAddressBar("rivre", deleted = "rivre", inserted = "river "))
        assertEquals("not the first word", "a river ", inAnAddressBar("a rivre", deleted = "rivre", inserted = "river "))
        assertEquals("a word taken back", "rivre", inAnAddressBar("river ", deleted = "river ", inserted = "rivre"))
        assertEquals("a phrase", "down the river ", inAnAddressBar("dtr", deleted = "dtr", inserted = "down the river "))
    }

    /** An app that begins its input anew at every change takes the first call of an edit and drops the others. */
    @Test
    fun whatOnlyGoesInGoesInByOneCall() {
        assertEquals(listOf("river "), edit("down the ", deleted = "", inserted = "river ").pieces)
        assertEquals(listOf(" river"), edit("down the", deleted = "", inserted = " river").pieces)
        assertEquals("only taken away", emptyList<String>(), edit("river ", deleted = "river ", inserted = "").pieces)
    }

    @Test
    fun theEditSendsItsPiecesInOrderAndNoneAfterARefusal() {
        val body = ServiceSource.function("replaceAroundCaretVerified")
        assertTrue("committedOk = deletedOk && expect.pieces.all { ic.commitText(it, 1) }" in body)
        assertEquals(1, Regex("""commitText\(""").findAll(body).count())
    }
}
