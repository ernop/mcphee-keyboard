package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.PrivateTexts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A private text is found where it stands, whoever put it there and however often its field is left. */
class PrivateTextsTest {
    private val texts = PrivateTexts()

    private fun found(field: String, text: String, clip: String? = null) = texts.standIn(field, text, clip)

    @Test
    fun aFieldEnteredAgainIsPrivateWhileItStillShowsWhatWasPutIn() {
        texts.putInto("mail/7", "zq9 Quorl!")
        assertTrue(found("mail/7", "my note\nzq9 Quorl! and more"))
        assertFalse("sent or deleted", found("mail/7", "my note"))
        assertTrue("and put back", found("mail/7", "zq9 Quorl!"))
        assertFalse("another field", found("chat/7", "zq9 Quorl!"))
        texts.putInto("mail/7", "0451")
        assertTrue("a second one beside the first", found("mail/7", "0451") && found("mail/7", "zq9 Quorl!"))
    }

    /** The app's own Paste tells the keyboard nothing; a password manager clears the clipboard soon afterwards. */
    @Test
    fun aClipThatTheAppPastedIsFoundAndRememberedForItsField() {
        assertFalse("not pasted", found("mail/7", "my note", clip = "zq9 Quorl!"))
        assertFalse(found("mail/7", "zq9 Quorl!"))
        assertTrue(found("mail/7", "my note zq9 Quorl!", clip = "zq9 Quorl!"))
        assertTrue("the clipboard is empty by now", found("mail/7", "my note zq9 Quorl!"))
        assertTrue("another clip is there", found("mail/7", "my note zq9 Quorl!", clip = "0451"))
        assertFalse(found("chat/7", "my note zq9 Quorl!"))
    }

    @Test
    fun blanksThatTheAppChangedMakeNoDifference() {
        texts.putInto("mail/7", " zq9 Quorl!\nwibble ")
        for (shown in listOf("zq9 Quorl! wibble", "zq9 Quorl!\n\nwibble", "zq9 Quorl!\u00a0wibble")) assertTrue(shown, found("mail/7", shown))
        // Blanks alone are no text to look for.
        texts.putInto("chat/7", " \n")
        assertFalse(found("chat/7", "my note", clip = ""))
        assertFalse(found("chat/7", "my note", clip = "  "))
    }
}
