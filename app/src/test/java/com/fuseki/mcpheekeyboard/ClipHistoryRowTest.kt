package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClipHistoryRowTest {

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
    fun everyRowSetsItsPicture() {
        val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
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
