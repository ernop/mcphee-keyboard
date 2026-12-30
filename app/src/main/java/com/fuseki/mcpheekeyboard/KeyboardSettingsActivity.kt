package com.fuseki.mcpheekeyboard

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.board.FreeBoard
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.framed

/**
 * Full-screen dedicated Keyboard Settings window launched directly over the app being typed in
 * from the `KB` dock's Settings button. Holds all keyboard geometry, keycap appearance, Shift
 * up-leveling, touch adaptation, and typing behavior toggles in cleanly grouped cards, saving
 * live to [PrefsStore] and closing straight back to the previous app via Done / Back.
 */
class KeyboardSettingsActivity : AppCompatActivity() {

    private lateinit var prefsStore: PrefsStore
    private var isSyncing: Boolean = false

    private val density by lazy { resources.displayMetrics.density }
    private fun dp(v: Int): Int = (v * density).toInt()

    private var colorCardBg: Int = 0
    private var colorPageBg: Int = 0
    private var colorSpecialBg: Int = 0
    private var colorAccent: Int = 0
    private var colorBorder: Int = 0
    private var colorTextPrimary: Int = 0
    private var colorTextSecondary: Int = 0
    private var colorTextOnAccent: Int = 0

    private lateinit var subtitleText: TextView

    // Size & Rows
    private val heightPills = LinkedHashMap<PrefsStore.HeightPreset, StyledPill>()
    private lateinit var checkShowToolRow: CheckBox
    private lateinit var toolRowHeightLabel: TextView
    private lateinit var btnToolShorter: StyledPill
    private lateinit var btnToolTaller: StyledPill
    private lateinit var btnToolReset: StyledPill
    private lateinit var checkShowSuggestionRow: CheckBox
    private lateinit var checkNumberRow: CheckBox

    // Keycap Appearance
    private lateinit var checkCenterDot: CheckBox
    private lateinit var checkSpreadKeyLetters: CheckBox
    private lateinit var checkVowelAccent: CheckBox
    private lateinit var checkMuteRareLetters: CheckBox
    private lateinit var checkAlwaysUppercaseKeys: CheckBox
    private lateinit var checkAlphabeticalWithinKey: CheckBox

    // Shift Up-Leveling
    private lateinit var checkShiftArrows: CheckBox
    private lateinit var checkShiftDelete: CheckBox

    // Touch Adaptation
    private val adaptPills = LinkedHashMap<PrefsStore.TouchAdaptMode, StyledPill>()
    private lateinit var adaptDescText: TextView

    // Continuation Cues
    private val continuationPills = LinkedHashMap<PrefsStore.ContinuationCueMode, StyledPill>()
    private lateinit var continuationDescText: TextView

    // Typing & Feedback
    private lateinit var checkLettersFollow: CheckBox
    private lateinit var lettersFollowHint: TextView
    private lateinit var checkCornerFlick: CheckBox
    private lateinit var checkSlideTyping: CheckBox
    private lateinit var checkAutoCorrect: CheckBox
    private lateinit var checkAutoCap: CheckBox
    private lateinit var checkHaptics: CheckBox

    private data class StyledPill(
        val view: TextView,
        val bg: GradientDrawable,
    )

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { syncFromStore() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsStore = PrefsStore(this)

        colorCardBg = ContextCompat.getColor(this, R.color.key_background)
        colorPageBg = ContextCompat.getColor(this, R.color.keyboard_background)
        colorSpecialBg = ContextCompat.getColor(this, R.color.key_special_background)
        colorAccent = ContextCompat.getColor(this, R.color.key_action_background)
        colorBorder = ContextCompat.getColor(this, R.color.key_border)
        colorTextPrimary = ContextCompat.getColor(this, R.color.text_primary)
        colorTextSecondary = ContextCompat.getColor(this, R.color.text_secondary)
        colorTextOnAccent = ContextCompat.getColor(this, R.color.text_on_accent)

        setContentView(buildContentView())
        wireListeners()
        syncFromStore()
        prefsStore.registerChangeListener(prefListener)
    }

    override fun onResume() {
        super.onResume()
        syncFromStore()
    }

    override fun onDestroy() {
        prefsStore.unregisterChangeListener(prefListener)
        super.onDestroy()
    }

    private fun buildContentView(): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(colorPageBg)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(24))
        }
        scroll.addView(
            root,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Header bar: Keyboard Settings · [All App] [Done]
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val title = TextView(this).apply {
            text = "Keyboard Settings"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colorTextPrimary)
        }
        subtitleText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(colorTextSecondary)
        }
        titleCol.addView(title)
        titleCol.addView(subtitleText)
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val appBtn = makePill("App", minW = dp(52), heightPx = dp(36), textSp = 13f) {
            startActivity(
                Intent(this, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        }.also {
            it.view.contentDescription = "Open full McPhee app hub (Writer, Dictionaries, AI, Telemetry)"
            stylePill(it, bg = colorCardBg, fg = colorTextPrimary, bold = false, stroke = colorBorder)
        }
        header.addView(
            appBtn.view,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginEnd = dp(8) },
        )

        val doneBtn = makePill("Done", minW = dp(64), heightPx = dp(36), textSp = 13.5f) {
            finish()
        }.also {
            it.view.contentDescription = "Close Keyboard Settings and return to app"
            stylePill(it, bg = colorAccent, fg = colorTextOnAccent, bold = true, stroke = null)
        }
        header.addView(doneBtn.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)))
        root.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Compact optional live scratchpad to test changes immediately if desired
        val testBoxBg = GradientDrawable().apply {
            setColor(colorCardBg)
            setStroke(dp(1).coerceAtLeast(1), colorBorder)
            cornerRadius = dp(8).toFloat()
        }
        val testField = EditText(this).apply {
            hint = "Test box (optional — tap here to preview live keyboard)"
            textSize = 14f
            setTextColor(colorTextPrimary)
            setHintTextColor(colorTextSecondary)
            background = testBoxBg
            setPadding(dp(12), dp(9), dp(12), dp(9))
            maxLines = 2
        }
        root.addView(
            testField,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            },
        )

        // Section 1: Size & Rows
        val sizeCard = addSectionCard(root, "Size & Rows")
        sizeCard.addView(makeSubLabel("Keyboard height"))
        val heightRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        PrefsStore.HeightPreset.entries.forEachIndexed { idx, preset ->
            val pill = makePill(preset.label, minW = dp(72), heightPx = dp(38), textSp = 13.5f) {
                if (prefsStore.heightPreset != preset) prefsStore.heightPreset = preset
            }
            heightPills[preset] = pill
            heightRow.addView(
                pill.view,
                LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    if (idx < PrefsStore.HeightPreset.entries.lastIndex) marginEnd = dp(6)
                },
            )
        }
        sizeCard.addView(
            heightRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(8)
            },
        )

        checkShowToolRow = makeCheckBox("Show top tools row (McP, AI, Clip, Mic, Nav)")
        sizeCard.addView(checkShowToolRow)

        val toolHeightRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), 0, dp(8))
        }
        toolRowHeightLabel = TextView(this).apply {
            textSize = 13.5f
            setTextColor(colorTextSecondary)
        }
        toolHeightRow.addView(toolRowHeightLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btnToolShorter = makePill("\u2212", minW = dp(42), heightPx = dp(34), textSp = 16f) {
            adjustToolRowHeight(-4)
        }.also {
            it.view.contentDescription = "Make Tools Row shorter"
            stylePill(it, bg = colorSpecialBg, fg = colorTextPrimary, bold = true, stroke = colorBorder)
        }
        btnToolTaller = makePill("+", minW = dp(42), heightPx = dp(34), textSp = 16f) {
            adjustToolRowHeight(+4)
        }.also {
            it.view.contentDescription = "Make Tools Row taller"
            stylePill(it, bg = colorSpecialBg, fg = colorTextPrimary, bold = true, stroke = colorBorder)
        }
        btnToolReset = makePill("Reset", minW = dp(58), heightPx = dp(34), textSp = 12.5f) {
            setToolRowHeight(FreeBoard.DEFAULT_TOOL_ROW_DP)
        }.also {
            stylePill(it, bg = colorCardBg, fg = colorTextSecondary, bold = false, stroke = colorBorder)
        }
        toolHeightRow.addView(btnToolShorter.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        toolHeightRow.addView(btnToolTaller.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        toolHeightRow.addView(btnToolReset.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)))
        sizeCard.addView(toolHeightRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        checkShowSuggestionRow = makeCheckBox("Show autocomplete & suggestions row")
        checkNumberRow = makeCheckBox("Show top number row")
        sizeCard.addView(checkShowSuggestionRow)
        sizeCard.addView(checkNumberRow)

        // Section 2: Keycap Appearance
        val appearCard = addSectionCard(root, "Keycap Appearance")
        checkCenterDot = makeCheckBox("Show center dot in middle of each letter key")
        checkSpreadKeyLetters = makeCheckBox("Spread letters evenly across each combined key")
        checkVowelAccent = makeCheckBox("Highlight vowels (a e i o u) in accent blue")
        checkMuteRareLetters = makeCheckBox("Dim rare letters (q z x j v k)")
        checkAlwaysUppercaseKeys = makeCheckBox("Always show uppercase letters on keycaps")
        checkAlphabeticalWithinKey = makeCheckBox("Sort letters alphabetically (A\u2013Z) within each combined key")
        listOf(
            checkCenterDot,
            checkSpreadKeyLetters,
            checkVowelAccent,
            checkMuteRareLetters,
            checkAlwaysUppercaseKeys,
            checkAlphabeticalWithinKey,
        ).forEach { appearCard.addView(it) }

        // Section 3: Shift Up-Leveling
        val shiftCard = addSectionCard(root, "Shift Dual-Function Keys")
        checkShiftArrows = makeCheckBox("Shift + arrow keys move by whole word (or line start/end)")
        checkShiftDelete = makeCheckBox("Shift + Backspace or Del deletes a whole word")
        val shiftNote = TextView(this).apply {
            text = "Only active when Shift is tapped, held, or locked by hand \u2014 never under automatic sentence capitalization."
            textSize = 12.5f
            setTextColor(colorTextSecondary)
            setPadding(dp(4), dp(4), dp(4), 0)
        }
        shiftCard.addView(checkShiftArrows)
        shiftCard.addView(checkShiftDelete)
        shiftCard.addView(shiftNote)

        // Section 4: Touch Adaptation
        val adaptCard = addSectionCard(root, "Touch Adaptation")
        val adaptRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        PrefsStore.TouchAdaptMode.entries.forEachIndexed { idx, mode ->
            val short = when (mode) {
                PrefsStore.TouchAdaptMode.OFF -> "Standard"
                PrefsStore.TouchAdaptMode.INVISIBLE -> "Invisible"
                PrefsStore.TouchAdaptMode.VISIBLE -> "Visible"
                PrefsStore.TouchAdaptMode.DIAGNOSTIC -> "Diag Dots"
            }
            val pill = makePill(short, minW = dp(64), heightPx = dp(38), textSp = 12.5f) {
                if (prefsStore.touchAdaptMode != mode) prefsStore.touchAdaptMode = mode
            }
            adaptPills[mode] = pill
            adaptRow.addView(
                pill.view,
                LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    if (idx < PrefsStore.TouchAdaptMode.entries.lastIndex) marginEnd = dp(5)
                },
            )
        }
        adaptCard.addView(
            adaptRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            },
        )
        adaptDescText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(colorTextSecondary)
            setPadding(dp(2), dp(6), dp(2), 0)
        }
        adaptCard.addView(adaptDescText)

        // Section 4b: Continuation Cues
        val contCard = addSectionCard(root, "Continuation Cues")
        val contRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        PrefsStore.ContinuationCueMode.entries.forEachIndexed { idx, mode ->
            val pill = makePill(mode.label, minW = dp(64), heightPx = dp(38), textSp = 12.5f) {
                if (prefsStore.continuationCueMode != mode) prefsStore.continuationCueMode = mode
            }
            continuationPills[mode] = pill
            contRow.addView(
                pill.view,
                LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    if (idx < PrefsStore.ContinuationCueMode.entries.lastIndex) marginEnd = dp(5)
                },
            )
        }
        contCard.addView(
            contRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            },
        )
        continuationDescText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(colorTextSecondary)
            setPadding(dp(2), dp(6), dp(2), 0)
        }
        contCard.addView(continuationDescText)

        // Section 5: Typing & Feedback
        val typingCard = addSectionCard(root, "Typing & Feedback")
        checkLettersFollow = makeCheckBox("Letters while typing follow the word")
        lettersFollowHint = TextView(this).apply {
            textSize = 12f
            setTextColor(colorTextSecondary)
            setPadding(dp(32), 0, dp(4), dp(4))
        }
        checkCornerFlick = makeCheckBox("Corner flick on merged keys (left/up/right or corners)")
        checkSlideTyping = makeCheckBox("Slide typing (glide across letters)")
        checkAutoCorrect = makeCheckBox("Auto-correct unambiguous typos on Space")
        checkAutoCap = makeCheckBox("Auto-capitalize sentence starts")
        checkHaptics = makeCheckBox("Haptic feedback on keypress")
        typingCard.addView(checkLettersFollow)
        typingCard.addView(lettersFollowHint)
        typingCard.addView(checkCornerFlick)
        typingCard.addView(checkSlideTyping)
        typingCard.addView(checkAutoCorrect)
        typingCard.addView(checkAutoCap)
        typingCard.addView(checkHaptics)

        return framed(scroll)
    }

    private fun wireListeners() {
        checkShowToolRow.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.showToolRow = checked
        }
        checkShowSuggestionRow.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.showSuggestionRow = checked
        }
        checkNumberRow.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.numberRowEnabled = checked
        }
        checkCenterDot.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.centerDotEnabled = checked
        }
        checkSpreadKeyLetters.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.spreadKeyLetters = checked
        }
        checkVowelAccent.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.vowelAccentEnabled = checked
        }
        checkMuteRareLetters.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.muteRareLetters = checked
        }
        checkAlwaysUppercaseKeys.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.alwaysUppercaseKeys = checked
        }
        checkAlphabeticalWithinKey.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.alphabeticalWithinKey = checked
        }
        checkShiftArrows.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.shiftUpLevelsArrows = checked
        }
        checkShiftDelete.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.shiftUpLevelsDelete = checked
        }
        checkLettersFollow.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) {
                val merged = KeyboardLayout.computeKeyGeometry(prefsStore.qwertyDesign).hasMergedKeys
                prefsStore.setLettersFollow(withMergedKeys = merged, follow = checked)
            }
        }
        checkCornerFlick.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.cornerFlickEnabled = checked
        }
        checkSlideTyping.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.slideTypingEnabled = checked
        }
        checkAutoCorrect.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.autoCorrectEnabled = checked
        }
        checkAutoCap.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.autoCapEnabled = checked
        }
        checkHaptics.setOnCheckedChangeListener { _, checked ->
            if (!isSyncing) prefsStore.hapticsEnabled = checked
        }
    }

    private fun currentEffectiveToolRowDp(): Int =
        prefsStore.qwertyDesign.board?.toolRowDp?.takeIf { it > 0 } ?: prefsStore.toolRowHeightDp

    private fun adjustToolRowHeight(deltaDp: Int) {
        setToolRowHeight(currentEffectiveToolRowDp() + deltaDp)
    }

    private fun setToolRowHeight(targetDp: Int) {
        val next = targetDp.coerceIn(FreeBoard.MIN_TOOL_ROW_DP, FreeBoard.MAX_TOOL_ROW_DP)
        val board = prefsStore.qwertyDesign.board
        if (board != null && board.toolRowDp > 0) {
            prefsStore.addBoard(board.copy(toolRowDp = if (next == FreeBoard.DEFAULT_TOOL_ROW_DP) 0 else next))
        }
        prefsStore.toolRowHeightDp = next
        syncFromStore()
    }

    private fun syncFromStore() {
        isSyncing = true
        try {
            val design = prefsStore.qwertyDesign
            val merged = KeyboardLayout.computeKeyGeometry(design).hasMergedKeys
            subtitleText.text = "${design.shortLabel} \u00b7 ${design.family.label}"

            heightPills.forEach { (preset, pill) ->
                val selected = preset == prefsStore.heightPreset
                stylePill(
                    pill = pill,
                    bg = if (selected) colorAccent else colorSpecialBg,
                    fg = if (selected) colorTextOnAccent else colorTextPrimary,
                    bold = selected,
                    stroke = if (selected) null else colorBorder,
                )
            }

            val showTools = prefsStore.showToolRow
            val toolDp = currentEffectiveToolRowDp()
            checkShowToolRow.isChecked = showTools
            toolRowHeightLabel.text = "Tools Row height: $toolDp dp"
            btnToolShorter.view.isEnabled = showTools && toolDp > FreeBoard.MIN_TOOL_ROW_DP
            btnToolShorter.view.alpha = if (btnToolShorter.view.isEnabled) 1f else 0.4f
            btnToolTaller.view.isEnabled = showTools && toolDp < FreeBoard.MAX_TOOL_ROW_DP
            btnToolTaller.view.alpha = if (btnToolTaller.view.isEnabled) 1f else 0.4f
            btnToolReset.view.isEnabled = showTools && toolDp != FreeBoard.DEFAULT_TOOL_ROW_DP
            btnToolReset.view.alpha = if (btnToolReset.view.isEnabled) 1f else 0.4f

            checkShowSuggestionRow.isChecked = prefsStore.showSuggestionRow
            checkNumberRow.isChecked = prefsStore.numberRowEnabled

            checkCenterDot.isChecked = prefsStore.centerDotEnabled
            checkSpreadKeyLetters.isChecked = prefsStore.spreadKeyLetters
            checkVowelAccent.isChecked = prefsStore.vowelAccentEnabled
            checkMuteRareLetters.isChecked = prefsStore.muteRareLetters
            checkAlwaysUppercaseKeys.isChecked = prefsStore.alwaysUppercaseKeys
            checkAlphabeticalWithinKey.isChecked = prefsStore.alphabeticalWithinKey

            checkShiftArrows.isChecked = prefsStore.shiftUpLevelsArrows
            checkShiftDelete.isChecked = prefsStore.shiftUpLevelsDelete

            val mode = prefsStore.touchAdaptMode
            adaptPills.forEach { (m, pill) ->
                val selected = m == mode
                stylePill(
                    pill = pill,
                    bg = if (selected) colorAccent else colorSpecialBg,
                    fg = if (selected) colorTextOnAccent else colorTextPrimary,
                    bold = selected,
                    stroke = if (selected) null else colorBorder,
                )
            }
            adaptDescText.text = when (mode) {
                PrefsStore.TouchAdaptMode.OFF -> "Standard: keys use their painted shapes; learned press offsets are unused."
                PrefsStore.TouchAdaptMode.INVISIBLE -> "Invisible: keys look as painted, while taps follow your learned borders."
                PrefsStore.TouchAdaptMode.VISIBLE -> "Visible: key borders shift visually to match your learned press zones."
                PrefsStore.TouchAdaptMode.DIAGNOSTIC -> "Diag Dots: visible learned borders plus a dot at each key's learned aim point."
            }

            val contMode = prefsStore.continuationCueMode
            continuationPills.forEach { (m, pill) ->
                val selected = m == contMode
                stylePill(
                    pill = pill,
                    bg = if (selected) colorAccent else colorSpecialBg,
                    fg = if (selected) colorTextOnAccent else colorTextPrimary,
                    bold = selected,
                    stroke = if (selected) null else colorBorder,
                )
            }
            continuationDescText.text = when (contMode) {
                PrefsStore.ContinuationCueMode.OFF -> "Off: all letter keys keep neutral styling and fixed borders."
                PrefsStore.ContinuationCueMode.FADE -> "Green + fade: after 4+ letters narrow to 1\u20135 exact longer words, available next keys highlight in green and unlikely keys fade softly while every key stays tappable at its anchor."
                PrefsStore.ContinuationCueMode.FADE_AND_EXPAND -> "Green + expand: highlights available next keys in green, fades unlikely keys, and grants adjacent green keys a narrow margin strip while keeping every key's core and anchor fixed."
            }

            checkCornerFlick.isChecked = prefsStore.cornerFlickEnabled
            checkLettersFollow.isChecked = prefsStore.lettersFollow(merged)
            checkLettersFollow.alpha = if (prefsStore.autoCorrectEnabled) 1f else 0.5f
            lettersFollowHint.text = if (merged) {
                "Applies to combined-letter layouts (like ${design.shortLabel})."
            } else {
                "Applies to single-letter layouts (like ${design.shortLabel})."
            }

            checkSlideTyping.isChecked = prefsStore.slideTypingEnabled
            checkSlideTyping.text = if (design.supportsQwertySwipe) {
                "Slide typing (glide across letters)"
            } else {
                "Slide typing (unavailable on ${design.shortLabel} \u2014 tap-only layout)"
            }
            checkSlideTyping.alpha = if (design.supportsQwertySwipe) 1f else 0.6f

            checkAutoCorrect.isChecked = prefsStore.autoCorrectEnabled
            checkAutoCap.isChecked = prefsStore.autoCapEnabled
            checkHaptics.isChecked = prefsStore.hapticsEnabled
        } finally {
            isSyncing = false
        }
    }

    private fun addSectionCard(parent: LinearLayout, title: String): LinearLayout {
        val bg = GradientDrawable().apply {
            setColor(colorCardBg)
            setStroke(dp(1).coerceAtLeast(1), colorBorder)
            cornerRadius = dp(10).toFloat()
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val heading = TextView(this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colorAccent)
            setPadding(dp(2), 0, 0, dp(4))
        }
        card.addView(heading)
        parent.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(10)
            },
        )
        return card
    }

    private fun makeSubLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(colorTextSecondary)
        setPadding(dp(2), dp(2), 0, 0)
    }

    private fun makeCheckBox(label: String): CheckBox = CheckBox(this).apply {
        text = label
        textSize = 14f
        setTextColor(colorTextPrimary)
        buttonTintList = ColorStateList.valueOf(colorAccent)
        setPadding(dp(6), dp(6), dp(4), dp(6))
    }

    private fun makePill(
        label: String,
        minW: Int,
        heightPx: Int,
        textSp: Float,
        onClick: () -> Unit,
    ): StyledPill {
        val bg = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
        }
        val tv = TextView(this).apply {
            text = label
            textSize = textSp
            gravity = Gravity.CENTER
            minWidth = minW
            minHeight = heightPx
            setPadding(dp(10), 0, dp(10), 0)
            background = bg
            setOnClickListener { onClick() }
        }
        return StyledPill(tv, bg)
    }

    private fun stylePill(pill: StyledPill, bg: Int, fg: Int, bold: Boolean, stroke: Int?) {
        pill.bg.setColor(bg)
        if (stroke != null) pill.bg.setStroke(dp(1).coerceAtLeast(1), stroke)
        else pill.bg.setStroke(0, 0)
        pill.view.setTextColor(fg)
        pill.view.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
}
