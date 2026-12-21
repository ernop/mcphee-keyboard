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
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore
import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.KeyboardView
import com.fuseki.mcpheekeyboard.ui.LayoutSwitcherBarView
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import com.fuseki.mcpheekeyboard.ui.EditingRowState
import com.fuseki.mcpheekeyboard.ui.UnifiedToolAreaView
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real production IME view hierarchy directly on-device via Android's measure/layout/draw
 * pipeline and saves lossless PNG screenshots of each layout design and the live Keyboard Chooser
 * (with real telemetry stats) to `files/layout_screenshots/`.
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
        val a2Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.A2_NAV_STRIP)
        val realA2Profile = store.computeTouchCalibration(
            qwertyDesign = null,
            heightPreset = null,
            geometry = a2Geom,
        )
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
                McPheeIssue(
                    id = "demo2",
                    kind = "grammar",
                    classification = "grammar",
                    value = "is are",
                    start = 10,
                    end = 16,
                    bestFix = McPheeFix(10, 16, "are"),
                ),
            ),
        )
        val sampleBackward = McPheeBackwardFix(found = true, from = "teh", to = "the")

        data class Spec(
            val fileName: String,
            val design: PrefsStore.QwertyDesign,
            val touchAdaptMode: PrefsStore.TouchAdaptMode,
            val profile: TouchCalibration.Profile,
            val numberRow: Boolean,
            val activeWord: String?,
            val suggestions: List<TapSuggestion>,
            val nextWords: List<String> = emptyList(),
            val analysis: McPheeAnalysis? = sampleGlobalAnalysis,
            val backwardFix: McPheeBackwardFix? = sampleBackward,
            val openLayoutChanger: Boolean = false,
            val voiceListening: Boolean = false,
            val voicePartialText: String? = null,
            val showToolRow: Boolean = true,
            val showSuggestionRow: Boolean = true,
            val alphabeticalWithinKey: Boolean = false,
            val spreadKeyLetters: Boolean = false,
            val vowelAccentEnabled: Boolean = false,
            val muteRareLetters: Boolean = false,
            val alwaysUppercaseKeys: Boolean = false,
        )

        val specs = listOf(
            Spec(
                fileName = "c1_comb_1.png",
                design = PrefsStore.QwertyDesign.C1_COMB_1,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "wuick",
                suggestions = listOf(
                    TapSuggestion("quick", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("wick", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                ),
            ),
            Spec(
                fileName = "c2_comb_2.png",
                design = PrefsStore.QwertyDesign.C2_COMB_2,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "xero",
                suggestions = listOf(
                    TapSuggestion("zero", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("xerox", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c3_comb_3.png",
                design = PrefsStore.QwertyDesign.C3_COMB_3,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "iust",
                suggestions = listOf(
                    TapSuggestion("just", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("must", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
                ),
            ),
            Spec(
                fileName = "c3s_rare_super.png",
                design = PrefsStore.QwertyDesign.C3S_RARE_SUPER,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "juestion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c4_comb_4.png",
                design = PrefsStore.QwertyDesign.C4_COMB_4,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "mu",
                suggestions = listOf(
                    TapSuggestion("my", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("much", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c6_comb_6.png",
                design = PrefsStore.QwertyDesign.C6_COMB_6,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "auestion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c8_comb_8.png",
                design = PrefsStore.QwertyDesign.C8_COMB_8,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "egerhthing",
                suggestions = listOf(
                    TapSuggestion("everything", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("everyday", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c9_super_nav.png",
                design = PrefsStore.QwertyDesign.C9_SUPER_NAV,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "egerhthing",
                suggestions = listOf(
                    TapSuggestion("everything", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("everyday", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c9_voice_listening.png",
                design = PrefsStore.QwertyDesign.C9_SUPER_NAV,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                voiceListening = true,
                voicePartialText = "okay it works and now live voice fills the entire tall predictions bar cleanly",
            ),
            Spec(
                fileName = "c10_c9_6col.png",
                design = PrefsStore.QwertyDesign.C10_C9_6COL,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "eierhthing",
                suggestions = listOf(
                    TapSuggestion("everything", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("everyday", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c11_c9_6col_15k.png",
                design = PrefsStore.QwertyDesign.C11_C9_6COL_15K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "auestion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c12_c9_6col_14k.png",
                design = PrefsStore.QwertyDesign.C12_C9_6COL_14K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "oehfoard",
                suggestions = listOf(
                    TapSuggestion("keyboard", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("keyboards", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c13_c9_5col_13k.png",
                design = PrefsStore.QwertyDesign.C13_C9_5COL_13K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "eierhthing",
                suggestions = listOf(
                    TapSuggestion("everything", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("everyday", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c14_c9_5col_12k.png",
                design = PrefsStore.QwertyDesign.C14_C9_5COL_12K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "diiderent",
                suggestions = listOf(
                    TapSuggestion("different", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("difference", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c15_c9_4col_10k.png",
                design = PrefsStore.QwertyDesign.C15_C9_4COL_10K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "iehooadd",
                suggestions = listOf(
                    TapSuggestion("keyboard", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("keyboards", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c16_astra_c.png",
                design = PrefsStore.QwertyDesign.C16_ASTRA_C,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "aheetion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c16_astra_c_styled.png",
                design = PrefsStore.QwertyDesign.C16_ASTRA_C,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                spreadKeyLetters = true,
                vowelAccentEnabled = true,
                muteRareLetters = true,
                alwaysUppercaseKeys = true,
            ),
            Spec(
                fileName = "c16b_centered.png",
                design = PrefsStore.QwertyDesign.C16B_CENTERED,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "aheetion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c16b_centered_styled.png",
                design = PrefsStore.QwertyDesign.C16B_CENTERED,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                spreadKeyLetters = true,
                vowelAccentEnabled = true,
                muteRareLetters = true,
                alwaysUppercaseKeys = true,
            ),
            Spec(
                fileName = "c16c_astra.png",
                design = PrefsStore.QwertyDesign.C16C_ASTRA,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "aheetion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c16c_astra_styled.png",
                design = PrefsStore.QwertyDesign.C16C_ASTRA,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                spreadKeyLetters = true,
                vowelAccentEnabled = true,
                muteRareLetters = true,
                alwaysUppercaseKeys = true,
            ),
            Spec(
                fileName = "c16d_down.png",
                design = PrefsStore.QwertyDesign.C16D_DOWN,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "aheetion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c16l_low.png",
                design = PrefsStore.QwertyDesign.C16L_LOW,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "aheetion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "l10_low_deck.png",
                design = PrefsStore.QwertyDesign.L10_LOW_DECK,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "ouestion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "k12_vowel_split.png",
                design = PrefsStore.QwertyDesign.K12_VOWEL_SPLIT,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "guestion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c16x_local.png",
                design = PrefsStore.QwertyDesign.C16X_LOCAL,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "euestion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c15r_split_r.png",
                design = PrefsStore.QwertyDesign.C15R_SPLIT_R,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "ehstion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "q12_local.png",
                design = PrefsStore.QwertyDesign.Q12_LOCAL,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "snestinn",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c16r_raised.png",
                design = PrefsStore.QwertyDesign.C16R_RAISED,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "ehstion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "q11_vowel_row.png",
                design = PrefsStore.QwertyDesign.Q11_VOWEL_ROW,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "stestion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c16_c9_10k.png",
                design = PrefsStore.QwertyDesign.C16_C9_10K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "aheetion",
                suggestions = listOf(
                    TapSuggestion("question", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("questions", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c17_c9_9k.png",
                design = PrefsStore.QwertyDesign.C17_C9_9K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "eieehithing",
                suggestions = listOf(
                    TapSuggestion("everything", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("everyone", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c18_c9_8k.png",
                design = PrefsStore.QwertyDesign.C18_C9_8K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "oehooadl",
                suggestions = listOf(
                    TapSuggestion("keyboard", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("keyboards", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c19_c9_7k.png",
                design = PrefsStore.QwertyDesign.C19_C9_7K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "iieieennt",
                suggestions = listOf(
                    TapSuggestion("different", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("difference", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c20_c9_6k.png",
                design = PrefsStore.QwertyDesign.C20_C9_6K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "oetooaii",
                suggestions = listOf(
                    TapSuggestion("keyboard", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("keyboards", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
            Spec(
                fileName = "c21_c9_5k.png",
                design = PrefsStore.QwertyDesign.C21_C9_5K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = "iioooeant",
                suggestions = listOf(
                    TapSuggestion("important", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION),
                    TapSuggestion("importance", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION),
                ),
            ),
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
                activeWord = null,
                suggestions = emptyList(),
                nextWords = listOf("the", "to"),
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
                fileName = "c16_alphabetical_minimal.png",
                design = PrefsStore.QwertyDesign.C16_C9_10K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                alphabeticalWithinKey = true,
            ),
            Spec(
                fileName = "c16_opt_spread.png",
                design = PrefsStore.QwertyDesign.C16_C9_10K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                spreadKeyLetters = true,
            ),
            Spec(
                fileName = "c16_opt_vowels.png",
                design = PrefsStore.QwertyDesign.C16_C9_10K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                vowelAccentEnabled = true,
            ),
            Spec(
                fileName = "c16_opt_dimrare.png",
                design = PrefsStore.QwertyDesign.C16_C9_10K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                muteRareLetters = true,
            ),
            Spec(
                fileName = "c16_opt_caps.png",
                design = PrefsStore.QwertyDesign.C16_C9_10K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                alwaysUppercaseKeys = true,
            ),
            Spec(
                fileName = "c16_opt_all.png",
                design = PrefsStore.QwertyDesign.C16_C9_10K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                spreadKeyLetters = true,
                vowelAccentEnabled = true,
                muteRareLetters = true,
                alwaysUppercaseKeys = true,
            ),
            Spec(
                fileName = "c18_opt_all.png",
                design = PrefsStore.QwertyDesign.C18_C9_8K,
                touchAdaptMode = PrefsStore.TouchAdaptMode.OFF,
                profile = TouchCalibration.EMPTY,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                showToolRow = false,
                showSuggestionRow = false,
                spreadKeyLetters = true,
                vowelAccentEnabled = true,
                muteRareLetters = true,
                alwaysUppercaseKeys = true,
            ),
            Spec(
                fileName = "layout_changer_bar.png",
                design = PrefsStore.QwertyDesign.A2_NAV_STRIP,
                touchAdaptMode = PrefsStore.TouchAdaptMode.VISIBLE,
                profile = realA2Profile,
                numberRow = false,
                activeWord = null,
                suggestions = emptyList(),
                nextWords = listOf("with", "that"),
                openLayoutChanger = true,
            ),
        )

        inst.runOnMainSync {
            for (spec in specs) {
                val toolArea = UnifiedToolAreaView(ctx)
                toolArea.setRowVisibility(
                    showToolRow = spec.showToolRow,
                    showSuggestionRow = spec.showSuggestionRow,
                )
                toolArea.renderUtilityControls(
                    cursorWord = null,
                    editing = EditingRowState(
                        editable = true, password = false, hasText = spec.activeWord != null, hasSelection = false,
                        hasClipboard = true, hasUndo = false, sensitive = false,
                    ),
                    navActive = false,
                    showNavButton = !spec.design.hasTopLevelNav,
                )
                toolArea.render(
                    runtimeState = McPheeRuntimeHolder.RuntimeState(status = McPheeRuntimeHolder.Status.READY),
                    analysis = spec.analysis,
                    backwardFix = spec.backwardFix,
                    fieldDisabledReason = null,
                    activeMcpheePanel = false,
                    activeAiPanel = false,
                    activeClipPanel = false,
                    activeLayoutChanger = spec.openLayoutChanger,
                    activeLayoutCode = spec.design.chipCode,
                    voiceListening = spec.voiceListening,
                    voicePartialText = spec.voicePartialText,
                    activeSuggestions = spec.suggestions,
                    activeWord = spec.activeWord,
                    activeWordIsUnknown = spec.activeWord != null,
                    suggestionGeneration = 1L,
                    nextWordPredictions = spec.nextWords,
                )

                val layoutSwitcher = LayoutSwitcherBarView(ctx).apply {
                    visibility = if (spec.openLayoutChanger) View.VISIBLE else View.GONE
                    render(
                        KeyboardChangerState.Snapshot(
                            design = spec.design,
                            previousDesign = PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
                            heightPreset = PrefsStore.HeightPreset.TALL,
                            numberRowEnabled = spec.numberRow,
                            showToolRow = spec.showToolRow,
                            showSuggestionRow = spec.showSuggestionRow,
                            alphabeticalWithinKey = spec.alphabeticalWithinKey,
                            spreadKeyLetters = spec.spreadKeyLetters,
                            vowelAccentEnabled = spec.vowelAccentEnabled,
                            muteRareLetters = spec.muteRareLetters,
                            alwaysUppercaseKeys = spec.alwaysUppercaseKeys,
                            touchAdaptMode = spec.touchAdaptMode,
                            slideTypingEnabled = true,
                            autoCorrectEnabled = true,
                            autoCapEnabled = true,
                            hapticsEnabled = false,
                            layoutStats = realLayoutStats,
                        ),
                    )
                }

                val kb = KeyboardView(ctx).apply {
                    setLayout(KeyboardLayout.QWERTY)
                    setQwertyDesign(spec.design)
                    setNumberRowEnabled(spec.numberRow)
                    setAlphabeticalWithinKey(spec.alphabeticalWithinKey)
                    setSpreadKeyLetters(spec.spreadKeyLetters)
                    setVowelAccentEnabled(spec.vowelAccentEnabled)
                    setMuteRareLetters(spec.muteRareLetters)
                    setAlwaysUppercaseKeys(spec.alwaysUppercaseKeys)
                    setHeightScale(PrefsStore.HeightPreset.TALL.scale)
                    setEnterLabel("Go")
                    setTouchAdaptation(spec.touchAdaptMode, spec.profile)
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
