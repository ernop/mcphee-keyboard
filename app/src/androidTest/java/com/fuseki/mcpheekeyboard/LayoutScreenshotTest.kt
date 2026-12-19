package com.fuseki.mcpheekeyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore
import com.fuseki.mcpheekeyboard.ui.ActiveWordStripView
import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.KeyboardView
import com.fuseki.mcpheekeyboard.ui.LayoutSwitcherBarView
import com.fuseki.mcpheekeyboard.ui.McpheeStripView
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real production IME view hierarchy directly on-device via Android's measure/layout/draw
 * pipeline and saves lossless PNG screenshots of each layout design to `files/layout_screenshots/`.
 */
class LayoutScreenshotTest {

    @Test
    fun renderAllCandidateLayoutsOnDevice() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val widthPx = ctx.resources.displayMetrics.widthPixels
        val density = ctx.resources.displayMetrics.density
        val outDir = File(ctx.filesDir, "layout_screenshots").apply { mkdirs() }

        // Load real on-device touch calibration for A2 so we visually verify the A/L/K Voronoi fix.
        val store = TelemetryStore(ctx)
        val a2Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.A2_NAV_STRIP)
        val realA2Profile = store.computeTouchCalibration(
            qwertyDesign = null,
            heightPreset = null,
            geometry = a2Geom,
        )

        data class Spec(
            val fileName: String,
            val design: PrefsStore.QwertyDesign,
            val touchAdaptMode: PrefsStore.TouchAdaptMode,
            val profile: TouchCalibration.Profile,
            val numberRow: Boolean,
            val activeWord: String,
            val suggestions: List<TapSuggestion>,
            val openLayoutChanger: Boolean = false,
        )

        val specs = listOf(
            Spec(
                fileName = "a2_voronoi_fixed.png",
                design = PrefsStore.QwertyDesign.A2_NAV_STRIP,
                touchAdaptMode = PrefsStore.TouchAdaptMode.VISIBLE,
                profile = realA2Profile,
                numberRow = false,
                activeWord = "teh",
                suggestions = listOf(
                    TapSuggestion("the", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("ten", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("tea", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                ),
            ),
            Spec(
                fileName = "r1_big8_quasi.png",
                design = PrefsStore.QwertyDesign.R1_BIG8_QUASI,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "keybaord",
                suggestions = listOf(
                    TapSuggestion("keyboard", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("keyboards", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                    TapSuggestion("keycard", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                ),
            ),
            Spec(
                fileName = "r2_merged_qwerty.png",
                design = PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "wuick",
                suggestions = listOf(
                    TapSuggestion("quick", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("wick", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("quickly", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "r3_split_qwerty.png",
                design = PrefsStore.QwertyDesign.R3_SPLIT_QWERTY,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "realy",
                suggestions = listOf(
                    TapSuggestion("really", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("ready", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("realm", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                ),
            ),
            Spec(
                fileName = "r4_kalq.png",
                design = PrefsStore.QwertyDesign.R4_KALQ,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "thire",
                suggestions = listOf(
                    TapSuggestion("there", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("their", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("three", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                ),
            ),
            Spec(
                fileName = "r5_ernest_split.png",
                design = PrefsStore.QwertyDesign.R5_ERNEST_SPLIT,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "zuick",
                suggestions = listOf(
                    TapSuggestion("quick", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("quickly", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                    TapSuggestion("quiz", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                ),
            ),
            Spec(
                fileName = "layout_changer_bar.png",
                design = PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
                touchAdaptMode = PrefsStore.TouchAdaptMode.INVISIBLE,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "wuick",
                suggestions = listOf(
                    TapSuggestion("quick", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("wick", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                ),
                openLayoutChanger = true,
            ),
        )

        inst.runOnMainSync {
            for (spec in specs) {
                val strip = McpheeStripView(ctx)
                strip.render(
                    runtimeState = McPheeRuntimeHolder.RuntimeState(status = McPheeRuntimeHolder.Status.READY),
                    analysis = null,
                    backwardFix = null,
                    activeWordIsUnknown = false,
                    fieldDisabledReason = null,
                    activeMcpheePanel = false,
                    activeAiPanel = false,
                    activeClipPanel = false,
                    activeLayoutChanger = spec.openLayoutChanger,
                    activeLayoutCode = spec.design.chipCode,
                )

                val layoutSwitcher = LayoutSwitcherBarView(ctx).apply {
                    visibility = if (spec.openLayoutChanger) View.VISIBLE else View.GONE
                    render(
                        KeyboardChangerState.Snapshot(
                            design = spec.design,
                            previousDesign = PrefsStore.QwertyDesign.A1_INVERTED_T,
                            heightPreset = PrefsStore.HeightPreset.TALL,
                            numberRowEnabled = spec.numberRow,
                            touchAdaptMode = spec.touchAdaptMode,
                            slideTypingEnabled = true,
                            autoCorrectEnabled = true,
                            autoCapEnabled = true,
                            hapticsEnabled = true,
                        ),
                    )
                }

                val activeStrip = ActiveWordStripView(ctx)
                activeStrip.render(
                    fieldDisabledReason = null,
                    swipeAlternatives = emptyList(),
                    activeSuggestions = spec.suggestions,
                    activeWord = spec.activeWord,
                    activeWordIsUnknown = true,
                    suggestionGeneration = 1L,
                    nextWordPredictions = emptyList(),
                    matchingPhrases = emptyList(),
                    crossSpaceMerge = null,
                    allowClipStripChips = false,
                    recentClips = emptyList(),
                )

                val kb = KeyboardView(ctx).apply {
                    setLayout(KeyboardLayout.QWERTY)
                    setQwertyDesign(spec.design)
                    setNumberRowEnabled(spec.numberRow)
                    setHeightScale(PrefsStore.HeightPreset.TALL.scale)
                    setEnterLabel("Go")
                    setTouchAdaptation(spec.touchAdaptMode, spec.profile)
                    setExtraBottomTouchPaddingPx((14 * density).toInt())
                }

                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.keyboard_background))
                    addView(strip)
                    addView(layoutSwitcher)
                    addView(activeStrip)
                    addView(kb)
                }

                val wSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
                val hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                root.measure(wSpec, hSpec)
                val measuredH = root.measuredHeight
                assertTrue("${spec.fileName} measured height must be > 0", measuredH > 0)
                root.layout(0, 0, widthPx, measuredH)
                // Re-measure/layout once more so HorizontalScrollView / fillViewport settles cleanly.
                root.measure(wSpec, View.MeasureSpec.makeMeasureSpec(measuredH, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, widthPx, measuredH)

                val bmp = Bitmap.createBitmap(widthPx, measuredH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                root.draw(canvas)

                val outFile = File(outDir, spec.fileName)
                FileOutputStream(outFile).use { fos ->
                    assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, fos))
                }
                bmp.recycle()
                kb.releaseCachedBitmap()
            }
        }

        for (spec in specs) {
            val f = File(outDir, spec.fileName)
            assertTrue("Missing rendered screenshot ${f.name}", f.exists() && f.length() > 1000L)
        }
    }
}
