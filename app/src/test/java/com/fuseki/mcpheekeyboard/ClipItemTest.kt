package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipItemTest {

    @Test
    fun shortensUrlsStripsTrackingAndMiddleTruncates() {
        val xUrl = ClipItem(content = "https://x.com/unseenai/status/1234567890?s=46&t=abc123&utm_source=share")
        assertEquals(ClipItem.CATEGORY_URL, xUrl.category)
        val xPrev = xUrl.preview(28)
        assertFalse("Should strip https://", xPrev.startsWith("http"))
        assertFalse("Should strip tracking query params", "utm_" in xPrev || "s=46" in xPrev)
        assertTrue("Should keep host and tail: $xPrev", xPrev.startsWith("x.com/") && xPrev.length <= 28)

        val ghUrl = ClipItem(content = "https://www.github.com/ernop/mcphee-keyboard/blob/master/KeyboardView.kt")
        val ghPrev = ghUrl.preview(30)
        assertFalse("Should strip www.", ghPrev.startsWith("www."))
        assertTrue("Should preserve host and filename via middle truncation: $ghPrev", ghPrev.startsWith("github.com/") && ghPrev.endsWith("KeyboardView.kt"))

        val ytUrl = ClipItem(content = "https://m.youtube.com/watch?v=dQw4w9WgXcQ&si=tracking123&feature=shared")
        val ytPrev = ytUrl.preview(40)
        assertEquals("youtube.com/watch?v=dQw4w9WgXcQ", ytPrev)
    }

    @Test
    fun cleansInvisibleWhitespaceAndDetectsOtp() {
        val messy = ClipItem(content = "\uFEFF  Hello\u200B\u00A0world \n  again  ")
        assertEquals(ClipItem.CATEGORY_TEXT, messy.category)
        assertEquals("Hello world again", messy.preview(40))

        val otp = ClipItem(content = "482910")
        assertEquals(ClipItem.CATEGORY_OTP, otp.category)
    }
}
