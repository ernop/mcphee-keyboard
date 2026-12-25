package com.fuseki.mcpheekeyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeBackwardFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.WordChip
import com.fuseki.mcpheekeyboard.suggest.WordRow
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore
import com.fuseki.mcpheekeyboard.ui.EditingRowState
import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.KeyboardView
import com.fuseki.mcpheekeyboard.ui.LayoutSwitcherBarView
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import com.fuseki.mcpheekeyboard.ui.UnifiedToolAreaView
import com.fuseki.mcpheekeyboard.voice.VoiceSegment
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import com.fuseki.mcpheekeyboard.voice.VoiceTiming
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real production IME view hierarchy directly on-device via Android's measure/layout/draw
 * pipeline and saves lossless PNG screenshots of each canonical layout design, the 2-layer Keyboard
 * Chooser, and the persistent Voice Dictation deck to `files/layout_screenshots/`.
 */
class LayoutScreenshotTest {

    @Test
    fun renderAllCandidateLayoutsOnDevice() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val widthPx = ctx.resources.displayMetrics.widthPixels
        val density = ctx.resources.displayMetrics.density
        val outDir = File(ctx.filesDir, "layout_screenshots").apply { mkdirs() }

        val store = TelemetryStore(ctx)
        val realLayoutStats = store.queryLayoutTelemetryStats()

        val sampleGlobalAnalysis = McPheeAnalysis(
            issues = listOf(
                McPheeIssue(
                    id = "demo1",
                    kind = "word",
                    classification = "misspelled",
                    value = "wrld",
                    start = 0,
                    end = 4,
                    bestFix = McPheeFix(0, 4, "world"),
                ),
            ),
        )
        val sampleBackward = McPheeBackwardFix(found = true, from = "teh", to = "the")

        data class Spec(
            val fileName: String,
            val design: PrefsStore.QwertyDesign,
            val touchAdaptMode: PrefsStore.TouchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
            val openLayoutChanger: Boolean = false,
            val expandCatalog: Boolean = false,
            val voiceSession: VoiceSessionSnapshot = VoiceSessionSnapshot(),
            val vowelAccentEnabled: Boolean = false,
            val muteRareLetters: Boolean = false,
        )

        val specs = buildList {
            for (design in PrefsStore.QwertyDesign.entries) {
                add(Spec(fileName = "${design.id}.png", design = design))
            }
            add(
                Spec(
                    fileName = "chooser_compact.png",
                    design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
                    openLayoutChanger = true,
                    vowelAccentEnabled = true,
                    muteRareLetters = true,
                ),
            )
            add(
                Spec(
                    fileName = "chooser_catalog_open.png",
                    design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
                    openLayoutChanger = true,
                    expandCatalog = true,
                ),
            )
            add(
                Spec(
                    fileName = "voice_deck_listening.png",
                    design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
                    voiceSession = VoiceSessionSnapshot(
                        sessionId = 1L,
                        state = VoiceSessionState.LISTENING,
                        segments = listOf(VoiceSegment("First dictated thought stays buffered.")),
                        currentPartial = "Continuing without cutting off",
                        timing = VoiceTiming(startedAtMs = System.currentTimeMillis() - 42_000L),
                    ),
                ),
            )
        }

        val sampleRow = WordRow(
            listOf(
                WordChip.Word(TapSuggestion("everything", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION)),
                WordChip.Word(TapSuggestion("egerhthing", autoCommit = false, kind = TapSuggestion.Kind.LITERAL)),
                WordChip.Capital("egerhthing", "\u2191E"),
                WordChip.Word(TapSuggestion("everyday", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION)),
                WordChip.Save("egerhthing"),
            ),
        )

        inst.runOnMainSync {
            for (spec in specs) {
                val toolArea = UnifiedToolAreaView(ctx)
                toolArea.renderUtilityControls(
                    cursorWord = null,
                    editing = EditingRowState(
                        editable = true,
                        password = false,
                        hasText = true,
                        hasSelection = false,
                        hasClipboard = true,
                        hasUndo = false,
                        sensitive = false,
                    ),
                    navActive = false,
                    showNavButton = !spec.design.hasTopLevelNav,
                )
                toolArea.render(
                    runtimeState = McPheeRuntimeHolder.RuntimeState(status = McPheeRuntimeHolder.Status.READY),
                    analysis = sampleGlobalAnalysis,
                    backwardFix = sampleBackward,
                    fieldDisabledReason = null,
                    activeMcpheePanel = false,
                    activeAiPanel = false,
                    activeClipPanel = false,
                    activeLayoutChanger = spec.openLayoutChanger,
                    activeLayoutCode = spec.design.chipCode,
                    voiceSession = spec.voiceSession,
                    activeWord = "egerhthing",
                    wordRow = sampleRow,
                    suggestionGeneration = 1L,
                    nextWordPredictions = emptyList(),
                )

                val layoutSwitcher = LayoutSwitcherBarView(ctx).apply {
                    visibility = if (spec.openLayoutChanger) View.VISIBLE else View.GONE
                    render(
                        KeyboardChangerState.Snapshot(
                            design = spec.design,
                            previousDesign = PrefsStore.QwertyDesign.COMPACT_16_LOCAL,
                            heightPreset = PrefsStore.HeightPreset.TALL,
                            numberRowEnabled = false,
                            vowelAccentEnabled = spec.vowelAccentEnabled,
                            muteRareLetters = spec.muteRareLetters,
                            touchAdaptMode = spec.touchAdaptMode,
                            lettersFollow = KeyboardLayout.computeKeyGeometry(spec.design).hasMergedKeys,
                            slideTypingEnabled = true,
                            autoCorrectEnabled = true,
                            autoCapEnabled = true,
                            hapticsEnabled = false,
                            layoutStats = realLayoutStats,
                        ),
                    )
                    setCatalogExpanded(spec.expandCatalog)
                }

                val kb = KeyboardView(ctx).apply {
                    setLayout(KeyboardLayout.QWERTY)
                    setQwertyDesign(spec.design)
                    setNumberRowEnabled(false)
                    setVowelAccentEnabled(spec.vowelAccentEnabled)
                    setMuteRareLetters(spec.muteRareLetters)
                    setHeightScale(PrefsStore.HeightPreset.TALL.scale)
                    setEnterLabel("Go")
                    setTouchAdaptation(spec.touchAdaptMode, TouchCalibration.EMPTY)
                    setExtraBottomTouchPaddingPx((14 * density).toInt())
                }

                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.keyboard_background))
                    addView(toolArea)
                    addView(layoutSwitcher)
                    addView(kb)
                }

                val wSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
                val hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                root.measure(wSpec, hSpec)
                val measuredH = root.measuredHeight
                assertTrue("${spec.fileName} measured height must be > 0", measuredH > 0)
                root.layout(0, 0, widthPx, measuredH)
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
