package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClipHistoryRowTest {

    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private val image = ClipItem(
        content = "",
        category = ClipItem.CATEGORY_IMAGE,
        imagePath = "/clips/a.png",
        mimeType = "image/png",
        imageWidth = 1080,
        imageHeight = 1920,
    )

    @Test
    fun anImageClipIsNamedByItsSizeAndATextClipByItsText() {
        assertEquals("Image \u00b7 1080\u00d71920 PNG", image.historyText())
        assertEquals(" two\n lines ", ClipItem(content = " two\n lines ").historyText())
    }

    @Test
    fun anImageClipWithoutAPictureSaysWhy() {
        assertEquals(
            "Image \u00b7 1080\u00d71920 PNG \u00b7 file no longer available",
            image.missingPictureText(fileExists = false),
        )
        assertEquals("Image \u00b7 1080\u00d71920 PNG \u00b7 no preview", image.missingPictureText(fileExists = true))
    }

    @Test
    fun theSearchFindsAClipByWhatItsLineShows() {
        assertTrue(image.isFoundBy("image"))
        assertTrue(image.isFoundBy(" 1920 "))
        val text = ClipItem(content = "50% of the \u00c4pfel_1")
        for (query in listOf("OF THE", "\u00e4pfel", "50%", "l_1", "", "  ")) assertTrue(query, text.isFoundBy(query))
        for (query in listOf("5%", "image", "l1")) assertFalse(query, text.isFoundBy(query))
    }

    /** An empty list says whether nothing is saved or nothing was found. */
    @Test
    fun anEmptyListNamesItsReason() {
        val reload = File(main, "java/com/fuseki/mcpheekeyboard/clipboard/ClipboardHistoryActivity.kt").readText()
            .substringAfter("private fun reload()").substringBefore("\n    }\n")
        assertTrue(
            "if (query.isBlank()) R.string.clipboard_empty else R.string.clipboard_nothing_found" in reload,
        )
    }

    /** A clip copied since the keyboard's own list was last open stands at its beginning. */
    @Test
    fun theKeyboardsListOpensAtItsBeginning() {
        val panel = File(main, "java/com/fuseki/mcpheekeyboard/ui/ClipboardPanelView.kt").readText()
        fun body(name: String) = panel.substringAfter("fun $name(").substringBefore("\n    }\n")
        assertTrue("fun showNewest() = listScroll.scrollTo(0, 0)" in panel)
        val shown = body("setVisibility").substringAfter("if (!wasVisible && visibility == View.VISIBLE) {")
        assertTrue(shown.indexOf("renderBody()") in 0 until shown.indexOf("showNewest()"))
        assertTrue(body("openTab").indexOf("renderBody()") in 0 until body("openTab").indexOf("showNewest()"))
    }

    @Test
    fun everyRowSetsItsPicture() {
        val row = File(main, "res/layout/item_clip.xml").readText()
        assertTrue(Regex("""<ImageView\s+android:id="@\+id/imageClip"""").containsMatchIn(row))
        val activity =
            File(main, "java/com/fuseki/mcpheekeyboard/clipboard/ClipboardHistoryActivity.kt").readText()
        val bind = activity.substringAfter("override fun onBindViewHolder(").substringBefore("\n        }\n")
        assertTrue("bindPicture(holder, item)" in bind)
        val picture = activity.substringAfter("private fun bindPicture(").substringBefore("\n        }\n")
        // A row shown again for another clip must not keep, or later receive, the earlier clip's picture.
        assertTrue(picture.indexOf("pictureJob?.cancel()") in 0 until picture.indexOf("ClipThumbnailCache."))
        assertTrue(Regex("""withContext\(Dispatchers\.IO\) \{\s*ClipThumbnailCache\.getOrDecode\(""").containsMatchIn(picture))
    }
}
