package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import com.fuseki.mcpheekeyboard.clipboard.ClipboardRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipItemTest {

    @Test
    fun shortensUrlsStripsTrackingAndCompressesSingleUrlsFromAnyHost() {
        val xUrl = ClipItem(content = "https://x.com/unseenai/status/1893409238409283409?s=46&t=abc123&utm_source=share")
        assertEquals(ClipItem.CATEGORY_URL, xUrl.category)
        val xPrev = xUrl.preview(34)
        assertFalse("Should strip https://", xPrev.startsWith("http"))
        assertFalse("Should strip tracking query params", "utm_" in xPrev || "s=46" in xPrev)
        assertEquals("x.com/unseenai/\u2026", xPrev)

        val ghUrl = ClipItem(content = "https://www.github.com/ernop/mcphee-keyboard/blob/master/KeyboardView.kt")
        val ghPrev = ghUrl.preview(34)
        assertFalse("Should strip www.", ghPrev.startsWith("www."))
        assertEquals("github.com/\u2026/KeyboardView.kt", ghPrev)
        assertEquals("/\u2026/KeyboardView.kt", ghUrl.pathPreview(30))

        val docUrl = ClipItem(content = "https://docs.google.com/document/d/1a2b3c4d5e6f7g8h9i0j/edit?usp=sharing")
        val docPrev = docUrl.preview(34)
        assertEquals("docs.google.com/document/\u2026", docPrev)

        val uuidUrl = ClipItem(content = "https://brandnew.example/items/550e8400-e29b-41d4-a716-446655440000")
        assertEquals("brandnew.example/items/550e\u2026", uuidUrl.preview(34))

        val ytUrl = ClipItem(content = "https://m.youtube.com/watch?v=dQw4w9WgXcQ&si=tracking123&feature=shared")
        assertEquals("youtube.com/watch?v=dQw4\u2026", ytUrl.preview(34))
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

    @Test
    fun identifiesEphemeralBrowserBlobUrls() {
        assertTrue(ClipboardRepository.isEphemeralBrowserBlobUrl("blob:https://multiimageclient.example/550e8400"))
        assertTrue(ClipboardRepository.isEphemeralBrowserBlobUrl("  BLOB:http://localhost:8080/abc"))
        assertFalse(ClipboardRepository.isEphemeralBrowserBlobUrl("https://multiimageclient.example/photo.png"))
        assertFalse(ClipboardRepository.isEphemeralBrowserBlobUrl("a blob of paint"))
    }

    @Test
    fun formatsImageClipMetadataAndExtensionsCleanly() {
        assertEquals("png", ClipItem.imageExtensionForMime("image/png"))
        assertEquals("jpg", ClipItem.imageExtensionForMime("image/jpeg"))
        assertEquals("webp", ClipItem.imageExtensionForMime("image/webp; charset=binary"))
        assertEquals("gif", ClipItem.imageExtensionForMime("image/gif"))
        assertEquals("Image \u00b7 1080\u00d71920 PNG", ClipItem.formatImageLabel(1080, 1920, "image/png"))
        assertEquals("Image \u00b7 JPG", ClipItem.formatImageLabel(0, 0, "image/jpeg"))

        val img = ClipItem(
            id = 42L,
            content = "Image \u00b7 800\u00d7600 PNG",
            category = ClipItem.CATEGORY_IMAGE,
            imagePath = "/data/user/0/com.fuseki.mcpheekeyboard/files/clipboard_images/abc.png",
            mimeType = "image/png",
        )
        assertTrue(img.isImage)
        assertEquals("Image \u00b7 800\u00d7600 PNG", img.preview(40))
        assertEquals("Image \u00b7 800\u00d7600 PNG", img.metadataSummary())

        val textClip = ClipItem(content = "hello")
        assertFalse(textClip.isImage)
    }
}
