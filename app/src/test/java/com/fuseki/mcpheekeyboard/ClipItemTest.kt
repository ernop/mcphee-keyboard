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
        assertEquals("OTP \u00b7 6 digits", otp.metadataSummary())
    }

    @Test
    fun groupsUnpinnedUrlsByHostWhileKeepingPinnedClipsTopLevel() {
        val pinnedGh = ClipItem(id = 1, content = "https://github.com/ernop/pinned", isPinned = true)
        val gh1 = ClipItem(id = 2, content = "https://www.github.com/ernop/mcphee-keyboard/issues/1")
        val note = ClipItem(id = 3, content = "Buy groceries on the way home")
        val gh2 = ClipItem(id = 4, content = "https://github.com/ernop/mcphee-keyboard/pulls/2")
        val singleUrl = ClipItem(id = 5, content = "https://example.org/docs")

        val grouped = ClipItem.groupForDrawer(listOf(pinnedGh, gh1, note, gh2, singleUrl))
        assertEquals(4, grouped.size)
        assertTrue(grouped[0] is ClipItem.ClipDisplayEntry.Single)
        assertEquals(pinnedGh.id, (grouped[0] as ClipItem.ClipDisplayEntry.Single).clip.id)

        val ghGroup = grouped[1] as ClipItem.ClipDisplayEntry.DomainGroup
        assertEquals("github.com", ghGroup.host)
        assertEquals(listOf(gh1.id, gh2.id), ghGroup.clips.map { it.id })

        assertTrue(grouped[2] is ClipItem.ClipDisplayEntry.Single)
        assertTrue(grouped[3] is ClipItem.ClipDisplayEntry.Single)
    }
}
