package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.EditMeter
import com.fuseki.mcpheekeyboard.mcphee.HeldEnter
import com.fuseki.mcpheekeyboard.mcphee.WordEnd.Enter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** An app that begins its input anew at the change of a word drops the Enter that follows that change. */
class HeldEnterTest {
    private val sent = EditMeter.Mark(edits = 7)
    private val send = HeldEnter(Enter.ACTION, "the", sent)

    @Test
    fun enterActsOnceTheFieldIsBackWithTheWordBeforeTheCaret() {
        assertEquals(true, send.actsAt("the", Enter.ACTION, sent))
        assertEquals("a field of capitals", true, send.actsAt("THE", Enter.ACTION, sent))
    }

    @Test
    fun enterActsNeitherOnOtherTextNorAsAnotherKey() {
        assertEquals("the app took the text", false, send.actsAt("", Enter.ACTION, sent))
        assertEquals("the word is not the one written", false, send.actsAt("teh", Enter.ACTION, sent))
        assertEquals("a line break is no Send", false, HeldEnter(Enter.LINE_BREAK, "the", sent).actsAt("the", Enter.ACTION, sent))
    }

    @Test
    fun enterIsForgottenOnceTheKeyboardHasWrittenSomethingElse() {
        assertNull(send.actsAt("the", Enter.ACTION, sent + EditMeter.Mark(edits = 1)))
    }
}
