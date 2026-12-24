package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.image.PngStorageHelper
import com.fuseki.mcpheekeyboard.image.RenderedPngOutput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** The PNG Studio renders a preview for every change. Only a picture that is used becomes a stored file. */
class StudioPictureStorageTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val picture = byteArrayOf(1, 2, 3)

    private fun output(store: (ByteArray) -> File) = RenderedPngOutput(
        pngBytes = picture,
        widthPx = 1,
        heightPx = 1,
        durationMs = 1,
        engineLabel = "Local Phone",
        styleLabel = "Style",
        isAiGenerated = false,
        store = store,
    )

    private fun stored() = folder.root.list().orEmpty().size

    @Test
    fun aPreviewThatIsOnlyShownLeavesNoFileAndAUsedPictureOne() {
        val previews = List(20) { nr -> output { folder.newFile("$nr.png").apply { writeBytes(it) } } }
        previews.forEach { assertArrayEquals(picture, it.pngBytes) }
        assertEquals(0, stored())

        val used = previews.last()
        assertArrayEquals(picture, used.file.readBytes())
        assertEquals("copied, then shared: the same file", used.file, used.file)
        assertEquals(1, stored())
    }

    @Test
    fun aFailedWriteIsReportedAndTheNextUseStoresThePicture() {
        var full = true
        val output = output { if (full) throw IOException("full") else folder.newFile().apply { writeBytes(it) } }
        assertTrue(runCatching { output.file }.exceptionOrNull() is IOException)
        full = false
        assertArrayEquals(picture, output.file.readBytes())
    }

    /** Left behind, the part that still fitted would keep the last free space of a full phone. */
    @Test
    fun aFailedWriteLeavesNoPartOfThePictureBehind() {
        val target = File(folder.root, "a.png")
        val failed = runCatching {
            PngStorageHelper.writeInPlace(target) {
                it.writeBytes(picture)
                throw IOException("full")
            }
        }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(0, stored())

        PngStorageHelper.writeInPlace(target) { it.writeBytes(picture) }
        assertArrayEquals(picture, target.readBytes())
        assertEquals(1, stored())
    }

    private val main = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        .resolve("com/fuseki/mcpheekeyboard")
    private val studio = main.resolve("image/HandwritingOutputActivity.kt").readText()

    private fun body(signature: String): String {
        val start = studio.indexOf(signature)
        check(start >= 0) { signature }
        return studio.substring(start, studio.indexOf("\n    }\n", start))
    }

    /** The Studio cannot run here. */
    @Test
    fun renderingAndShowingAPreviewStoresNothing() {
        assertTrue("LocalHandwritingRenderer.render(" in body("private fun scheduleLocalRender("))
        assertFalse("renderToPng stores what it renders", "renderToPng(" in studio)
        assertFalse(Regex("""\.file\b""").containsMatchIn(body("private fun showOutputPreview(")))
    }

    /** A full phone refuses the write. That must cost neither the app nor an AI picture that was paid for. */
    @Test
    fun aFailedWriteIsHandledWhereverTheStudioStoresAPicture() {
        val reads = studio.lines().filter { Regex("""\.file\b""").containsMatchIn(it) }
        assertTrue("$reads", reads.isNotEmpty() && reads.all { "runCatching { " in it })
    }

    /** The same in the keyboard's PNG tab. */
    @Test
    fun aPresetTapInThePanelStoresNothingAndAPictureInUseIsStoredInAScopeThatTells() {
        val preset = ServiceSource.function("onPngRunLocalPreset")
        assertTrue("LocalHandwritingRenderer.render(" in preset)
        val storing = ServiceSource.functions.filterValues { Regex("""\.file\b""").containsMatchIn(it) }.keys
        assertEquals(setOf("storedFile"), storing)
        val users = ServiceSource.functions.filterValues { "storedFile(picture)" in it }
        assertEquals(setOf("onPngRunAiPrompt", "usePngResult"), users.keys)
        for ((name, body) in users) {
            assertTrue(name, Regex("""serviceScope\.launch.*\{ [^\n]*storedFile\(picture\)""").containsMatchIn(body))
        }
    }

    /** An AI picture was paid for: it stands in the panel before the storage is asked, which may refuse it. */
    @Test
    fun anAiPictureIsShownBeforeItIsStored() {
        val run = ServiceSource.function("onPngRunAiPrompt")
        assertTrue(run.indexOf("preview = picture") in 0 until run.indexOf("storedFile(picture)"))
    }

    /** `getStringExtra` answers null for styled text, and the shared text is lost. */
    @Test
    fun sharedTextIsReadWithItsStylesInEveryScreen() {
        val readers = main.walk().filter { it.extension == "kt" }.flatMap { file ->
            Regex("""(\w+)\(Intent\.EXTRA_TEXT\)""").findAll(file.readText()).map { "${file.name}: ${it.groupValues[1]}" }
        }.toSet()
        assertEquals(
            setOf(
                "HandwritingOutputActivity.kt: getCharSequenceExtra",
                "WritingComposerActivity.kt: getCharSequenceExtra",
                "WritingComposerActivity.kt: hasExtra",
            ),
            readers,
        )
    }
}
