package com.fuseki.mcpheekeyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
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
            val spreadKeyLetters: Boolean = false,
            val alwaysUppercaseKeys: Boolean = false,
            val showToolsRow: Boolean = true,
            val showSuggestionsRow: Boolean = true,
            val publicStatsOnly: Boolean = false,
            val scrubBackspaceDemo: Boolean = false,
        )

        val specs = buildList {
            for (design in PrefsStore.QwertyDesign.entries) {
                add(Spec(fileName = "${design.id}.png", design = design))
            }
            add(
                Spec(
                    fileName = "c16_astra_styled.png",
                    design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
                    vowelAccentEnabled = true,
                    muteRareLetters = true,
                    spreadKeyLetters = true,
                    alwaysUppercaseKeys = true,
                ),
            )
            add(
                Spec(
                    fileName = "c16_astra_minimal_styled.png",
                    design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
                    vowelAccentEnabled = true,
                    muteRareLetters = true,
                    spreadKeyLetters = true,
                    alwaysUppercaseKeys = true,
                    showToolsRow = false,
                    showSuggestionsRow = false,
                ),
            )
            add(
                Spec(
                    fileName = "c16_astra_backspace_scrub.png",
                    design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
                    vowelAccentEnabled = true,
                    muteRareLetters = true,
                    spreadKeyLetters = true,
                    alwaysUppercaseKeys = true,
                    scrubBackspaceDemo = true,
                ),
            )
            add(
                Spec(
                    fileName = "chooser_public.png",
                    design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
                    openLayoutChanger = true,
                    vowelAccentEnabled = true,
                    muteRareLetters = true,
                    spreadKeyLetters = true,
                    alwaysUppercaseKeys = true,
                    publicStatsOnly = true,
                ),
            )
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
                toolArea.setRowVisibility(
                    showToolRow = spec.showToolsRow,
                    showSuggestionRow = spec.showSuggestionsRow,
                )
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
                            slideTypingEnabled = true,
                            layoutStats = if (spec.publicStatsOnly) emptyMap() else realLayoutStats,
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
                    setSpreadKeyLetters(spec.spreadKeyLetters)
                    setAlwaysUppercaseKeys(spec.alwaysUppercaseKeys)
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

                if (spec.scrubBackspaceDemo) {
                    val stepsSeen = mutableListOf<Int>()
                    kb.setKeyboardActionListener(
                        object : KeyboardView.KeyboardActionListener {
                            override fun onKeyPress(keyCode: Int, keyLabel: String, canonicalTap: com.fuseki.mcpheekeyboard.swipe.SwipePoint?, tapMetrics: KeyboardView.KeyTapMetrics?) = Unit
                            override fun onKeyLongPressCommit(charText: String, canonicalTap: com.fuseki.mcpheekeyboard.swipe.SwipePoint?, tapMetrics: KeyboardView.KeyTapMetrics?) = Unit
                            override fun onSwipeGesture(points: List<com.fuseki.mcpheekeyboard.swipe.SwipePoint>, pointTimesMs: List<Long>, tapMetrics: KeyboardView.KeyTapMetrics?) = Unit
                            override fun onCursorStep(deltaChars: Int, tapMetrics: KeyboardView.KeyTapMetrics?) = Unit
                            override fun onBackspaceScrubStart(): Int = 6
                            override fun onBackspaceScrubStep(step: Int) { stepsSeen.add(step) }
                            override fun onBackspaceScrubCommit(step: Int, tapMetrics: KeyboardView.KeyTapMetrics?) = Unit
                            override fun onBackspaceScrubCancel() = Unit
                            override fun onShiftHeld(held: Boolean) = Unit
                            override fun onKeyPressCancelled(cancel: KeyboardView.KeyPressCancel) = Unit
                        },
                    )
                    val downTime = SystemClock.uptimeMillis()
                    val startX = kb.width - 40f * density
                    val rowY = 28f * density
                    val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, rowY, 0)
                    val left1 = MotionEvent.obtain(downTime, downTime + 20L, MotionEvent.ACTION_MOVE, startX - 28f * density, rowY, 0)
                    val left4 = MotionEvent.obtain(downTime, downTime + 40L, MotionEvent.ACTION_MOVE, startX - 110f * density, rowY, 0)
                    val backRight = MotionEvent.obtain(downTime, downTime + 60L, MotionEvent.ACTION_MOVE, startX - 82f * density, rowY, 0)
                    kb.onTouchEvent(down)
                    kb.onTouchEvent(left1)
                    kb.onTouchEvent(left4)
                    kb.onTouchEvent(backRight)
                    down.recycle()
                    left1.recycle()
                    left4.recycle()
                    backRight.recycle()
                    assertTrue("Backspace scrub should advance left and step back right: $stepsSeen", stepsSeen == listOf(1, 4, 3))
                }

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
