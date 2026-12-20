package com.fuseki.mcpheekeyboard

import androidx.test.platform.app.InstrumentationRegistry
import com.fuseki.mcpheekeyboard.image.CardSizePreset
import com.fuseki.mcpheekeyboard.image.LocalHandwritingPresets
import com.fuseki.mcpheekeyboard.image.LocalHandwritingRenderer
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Renders real on-device handwritten PNG samples using Android's live Skia/Canvas/Typeface
 * pipeline into `files/handwriting_samples/` so visual quality and fill-the-card proportions
 * can be verified directly from real Pixel 9 output.
 */
class HandwritingRenderDeviceTest {

    @Test
    fun renderRealisticHandwritingSamplesOnDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val outDir = File(ctx.filesDir, "handwriting_samples").apply { mkdirs() }

        val samples = listOf(
            Triple("01_short_default_4x3.png", LocalHandwritingPresets.byId("fountain_letter").applyTo(CardSizePreset.LANDSCAPE_4_3), "See you on the ridge at 4:30 — bring water!"),
            Triple("02_medium_fountain_4x3.png", LocalHandwritingPresets.byId("fountain_letter").applyTo(CardSizePreset.LANDSCAPE_4_3), "Thank you for the afternoon walk along the ridge. Let's meet again next Saturday at 4:30 if the coast stays clear and warm."),
            Triple("03_vintage_cursive_square.png", LocalHandwritingPresets.byId("vintage_cursive").applyTo(CardSizePreset.SQUARE_1080), "Good writing is clear thinking made visible — take the quiet path home tonight."),
            Triple("04_notebook_pen_3x4.png", LocalHandwritingPresets.byId("notebook_pen").applyTo(CardSizePreset.PORTRAIT_3_4), "Sunday plan:\n\n1. Morning pickleball at Mitchell Park.\n2. Coffee and reading in the sun.\n3. Afternoon Go review with KataGo."),
            Triple("05_marker_index_card_4x6.png", LocalHandwritingPresets.byId("marker_card").applyTo(CardSizePreset.POSTCARD_4X6), "Happy birthday! Hope this year brings long trails, warm coffee, and plenty of quiet mornings."),
        )

        for ((name, style, text) in samples) {
            val res = LocalHandwritingRenderer.renderToPng(ctx, text, style, name)
            val dest = File(outDir, name)
            res.file.copyTo(dest, overwrite = true)
            assertTrue("Expected non-empty PNG $name", dest.length() > 10_000L)
        }
    }
}
