package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner

/**
 * 46dp stationary utility bar anchored above the McPhee strip.
 *
 * Zero-jump layout invariant (Issues 06 & 11):
 * - All 8 primary 1-tap controls (`✕w`, `Nav`, `Paste`, `All`, `Copy`, `Cut`, `Clear`, `↶`)
 *   sit at permanent X coordinates and never collapse with `View.GONE` (inactive ones dim in place).
 * - Contextual mid-word actions (`←✕`, `✕→`, `→|`) appear strictly to the RIGHT of the stationary
 *   controls so tapping inside a word or hitting space never shifts any button sideways.
 */
class ActionUtilityBarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onUndoLastEdit()
        fun onToggleNavPad()
        fun onPasteCurrent()
        fun onJumpWordEnd()
        fun onDeleteWholeWord()
        fun onDeleteWordBeforeCursor()
        fun onDeleteWordAfterCursor()
        fun onSelectAll()
        fun onCutAll()
        fun onCopyAll()
        fun onClearAll()
    }

    var listener: Listener? = null

    private val chipScroll: HorizontalScrollView
    private val chipRow: LinearLayout

    private val density = resources.displayMetrics.density
    private val bgStrip = ContextCompat.getColor(context, R.color.toolbar_background)
    private val borderColor = ContextCompat.getColor(context, R.color.key_border)
    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)
    private val btnSurface = ContextCompat.getColor(context, R.color.key_background)
    private val destructiveText = ContextCompat.getColor(context, R.color.error)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val undoBg = ContextCompat.getColor(context, R.color.swipe_candidate_bg)
    private val copiedText = ContextCompat.getColor(context, R.color.success)
    private val strokePx = dp(1).coerceAtLeast(1)
    private val cornerPx = dp(7).toFloat()

    // Stationary primary controls (fixed X slots sized edge-to-edge to viewport width, never shifting)
    private val primaryButtons: List<Pair<TextView, Float>>
    private val delWordBtn: TextView
    private val navBtn: TextView
    private val navBg: GradientDrawable
    private val pasteBtn: TextView
    private val allBtn: TextView
    private val copyBtn: TextView
    private val copyBg: GradientDrawable
    private val cutBtn: TextView
    private val clearBtn: TextView
    private val undoBtn: TextView
    private val undoBgDrawable: GradientDrawable

    // Contextual mid-word controls strictly to the RIGHT of stationary controls
    private val midWordDiv: View
    private val delBeforeBtn: TextView
    private val delAfterBtn: TextView
    private val jumpEndBtn: TextView

    private var lastWordStateKey: Int = -1
    private var lastAllowClipboardActions: Boolean? = null
    private var lastShowCopiedFeedback: Boolean? = null
    private var lastHasUndo: Boolean? = null
    private var lastUndoLabel: String? = null
    private var lastNavActive: Boolean? = null
    private var lastShowNavButton: Boolean? = null
    private var currentWidthPx: Int = 0

    init {
        orientation = VERTICAL
        setBackgroundColor(bgStrip)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44))

        chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        addView(chipScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val divider = View(context).apply {
            setBackgroundColor(borderColor)
        }
        addView(divider, LayoutParams(LayoutParams.MATCH_PARENT, strokePx))

        delWordBtn = createChip("\u2715w", "Delete whole word", btnSurface, destructiveText, borderColor) {
            listener?.onDeleteWholeWord()
        }
        navBg = makeChipDrawable(btnSurface, borderColor)
        navBtn = createChipWithDrawable("Nav", "Toggle navigation pad", navBg, textPrimary) {
            listener?.onToggleNavPad()
        }
        pasteBtn = createChip("Paste", "Paste current clipboard item", btnSurface, textPrimary, borderColor) {
            listener?.onPasteCurrent()
        }
        allBtn = createChip("All", "Select all", btnSurface, textPrimary, borderColor) {
            listener?.onSelectAll()
        }
        copyBg = makeChipDrawable(btnSurface, borderColor)
        copyBtn = createChipWithDrawable("CopyAll", "Copy all", copyBg, textPrimary) {
            listener?.onCopyAll()
        }
        cutBtn = createChip("Cut", "Cut all", btnSurface, destructiveText, borderColor) {
            listener?.onCutAll()
        }
        clearBtn = createChip("Clear", "Clear field without changing clipboard", btnSurface, destructiveText, borderColor) {
            listener?.onClearAll()
        }
        undoBgDrawable = makeChipDrawable(btnSurface, borderColor)
        undoBtn = createChipWithDrawable("\u21b6", "Undo last edit", undoBgDrawable, textPrimary) {
            listener?.onUndoLastEdit()
        }
        primaryButtons = listOf(
            delWordBtn to 0.88f,
            navBtn to 0.90f,
            pasteBtn to 1.12f,
            allBtn to 0.78f,
            copyBtn to 1.38f,
            cutBtn to 0.88f,
            clearBtn to 1.14f,
            undoBtn to 0.92f,
        )

        midWordDiv = createDivider()
        delBeforeBtn = createChip("\u2190\u2715", "Delete before cursor in word", btnSurface, destructiveText, borderColor) {
            listener?.onDeleteWordBeforeCursor()
        }
        delAfterBtn = createChip("\u2715\u2192", "Delete after cursor in word", btnSurface, destructiveText, borderColor) {
            listener?.onDeleteWordAfterCursor()
        }
        jumpEndBtn = createChip("\u2192|", "Move cursor to end of word", btnSurface, textPrimary, borderColor) {
            listener?.onJumpWordEnd()
        }

        midWordDiv.visibility = View.GONE
        delBeforeBtn.visibility = View.GONE
        delAfterBtn.visibility = View.GONE
        jumpEndBtn.visibility = View.GONE
    }

    fun render(
        cursorWord: TextEditPlanner.CursorWordContext?,
        allowClipboardActions: Boolean,
        showCopiedFeedback: Boolean,
        hasUndo: Boolean = false,
        undoLabel: String? = null,
        navActive: Boolean = false,
        showNavButton: Boolean = true,
    ) {
        val wordStateKey = when {
            cursorWord == null -> WORD_NONE
            cursorWord.isInsideWord -> WORD_INSIDE
            cursorWord.isAtWordStart -> WORD_START
            else -> WORD_END
        }
        if (
            wordStateKey == lastWordStateKey &&
            allowClipboardActions == lastAllowClipboardActions &&
            showCopiedFeedback == lastShowCopiedFeedback &&
            hasUndo == lastHasUndo &&
            undoLabel == lastUndoLabel &&
            navActive == lastNavActive &&
            showNavButton == lastShowNavButton
        ) {
            return
        }
        val copyChanged = allowClipboardActions != lastAllowClipboardActions || showCopiedFeedback != lastShowCopiedFeedback
        val undoChanged = hasUndo != lastHasUndo || undoLabel != lastUndoLabel
        val wordChanged = wordStateKey != lastWordStateKey
        val navChanged = navActive != lastNavActive
        val showNavChanged = showNavButton != lastShowNavButton

        lastWordStateKey = wordStateKey
        lastAllowClipboardActions = allowClipboardActions
        lastShowCopiedFeedback = showCopiedFeedback
        lastHasUndo = hasUndo
        lastUndoLabel = undoLabel
        lastNavActive = navActive
        lastShowNavButton = showNavButton

        if (showNavChanged) {
            setVis(navBtn, if (showNavButton) View.VISIBLE else View.GONE)
            layoutPrimaryButtons(currentWidthPx)
        }

        if (navChanged) {
            if (navActive) {
                navBtn.typeface = Typeface.DEFAULT_BOLD
                navBtn.setTextColor(textOnAccent)
                navBg.setColor(accentColor)
                navBg.setStroke(strokePx, accentColor)
            } else {
                navBtn.typeface = Typeface.DEFAULT
                navBtn.setTextColor(textPrimary)
                navBg.setColor(btnSurface)
                navBg.setStroke(strokePx, borderColor)
            }
        }

        if (undoChanged) {
            val targetLabel = if (hasUndo) (undoLabel ?: "\u21b6") else "\u21b6"
            if (undoBtn.text?.toString() != targetLabel) {
                undoBtn.text = targetLabel
            }
            if (hasUndo) {
                undoBtn.alpha = 1f
                undoBtn.isEnabled = true
                undoBtn.typeface = Typeface.DEFAULT_BOLD
                undoBtn.setTextColor(accentColor)
                undoBgDrawable.setColor(undoBg)
                undoBgDrawable.setStroke(strokePx, accentColor)
            } else {
                undoBtn.alpha = 0.34f
                undoBtn.isEnabled = false
                undoBtn.typeface = Typeface.DEFAULT
                undoBtn.setTextColor(textPrimary)
                undoBgDrawable.setColor(btnSurface)
                undoBgDrawable.setStroke(strokePx, borderColor)
            }
        }

        if (wordChanged) {
            val hasWord = wordStateKey != WORD_NONE
            delWordBtn.alpha = if (hasWord) 1f else 0.36f
            delWordBtn.isEnabled = hasWord

            val showMid = wordStateKey == WORD_INSIDE || wordStateKey == WORD_START
            setVis(midWordDiv, if (showMid) View.VISIBLE else View.GONE)
            setVis(delBeforeBtn, if (wordStateKey == WORD_INSIDE) View.VISIBLE else View.GONE)
            setVis(delAfterBtn, if (wordStateKey == WORD_INSIDE) View.VISIBLE else View.GONE)
            setVis(jumpEndBtn, if (showMid) View.VISIBLE else View.GONE)
        }

        if (copyChanged) {
            pasteBtn.alpha = if (allowClipboardActions) 1f else 0.34f
            pasteBtn.isEnabled = allowClipboardActions
            copyBtn.alpha = if (allowClipboardActions) 1f else 0.34f
            copyBtn.isEnabled = allowClipboardActions
            cutBtn.alpha = if (allowClipboardActions) 1f else 0.34f
            cutBtn.isEnabled = allowClipboardActions

            if (allowClipboardActions && showCopiedFeedback) {
                copyBtn.text = "Copied"
                copyBtn.contentDescription = "Copied all text"
                copyBtn.typeface = Typeface.DEFAULT_BOLD
                copyBtn.setTextColor(copiedText)
                copyBg.setColor(undoBg)
                copyBg.setStroke(strokePx, accentColor)
            } else {
                copyBtn.text = "CopyAll"
                copyBtn.contentDescription = "Copy all"
                copyBtn.typeface = Typeface.DEFAULT
                copyBtn.setTextColor(textPrimary)
                copyBg.setColor(btnSurface)
                copyBg.setStroke(strokePx, borderColor)
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || w == oldw) return
        currentWidthPx = w
        layoutPrimaryButtons(w)
    }

    private fun layoutPrimaryButtons(w: Int) {
        if (w <= 0) return
        val visibleButtons = primaryButtons.filter { it.first.visibility == View.VISIBLE }
        if (visibleButtons.isEmpty()) return
        val padH = dp(4) * 2
        val gap = dp(4)
        val totalGaps = gap * (visibleButtons.size - 1)
        val avail = (w - padH - totalGaps).coerceAtLeast(dp(320))
        val weightSum = visibleButtons.sumOf { it.second.toDouble() }.toFloat()
        var allocated = 0
        visibleButtons.forEachIndexed { idx, (btn, weight) ->
            val targetW = if (idx == visibleButtons.lastIndex) {
                (avail - allocated).coerceAtLeast(dp(38))
            } else {
                ((avail * (weight / weightSum)).toInt()).coerceAtLeast(dp(38))
            }
            allocated += targetW
            val lp = btn.layoutParams as LayoutParams
            val targetMarginEnd = if (idx == visibleButtons.lastIndex) 0 else gap
            if (lp.width != targetW || lp.marginEnd != targetMarginEnd) {
                lp.width = targetW
                lp.height = dp(37)
                lp.marginEnd = targetMarginEnd
                btn.layoutParams = lp
            }
        }
    }

    private fun setVis(v: View, visibility: Int) {
        if (v.visibility != visibility) {
            v.visibility = visibility
        }
    }

    private fun makeChipDrawable(bgColor: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = cornerPx
            setStroke(strokePx, strokeColor)
        }

    private fun createChip(
        label: String,
        description: String,
        bgColor: Int,
        fgColor: Int,
        strokeColor: Int,
        onClick: () -> Unit,
    ): TextView = createChipWithDrawable(
        label = label,
        description = description,
        bg = makeChipDrawable(bgColor, strokeColor),
        fgColor = fgColor,
        onClick = onClick,
    )

    private fun createChipWithDrawable(
        label: String,
        description: String,
        bg: GradientDrawable,
        fgColor: Int,
        onClick: () -> Unit,
    ): TextView {
        val chip = TextView(context).apply {
            text = label
            contentDescription = description
            textSize = 13.5f
            maxLines = 1
            typeface = Typeface.DEFAULT
            gravity = Gravity.CENTER
            setTextColor(fgColor)
            setPadding(dp(4), 0, dp(4), 0)
            minWidth = dp(40)
            background = bg
            setOnClickListener { onClick() }
        }
        chipRow.addView(
            chip,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(37)).apply {
                marginEnd = dp(4)
            },
        )
        return chip
    }

    private fun createDivider(): View {
        val div = View(context).apply {
            setBackgroundColor(borderColor)
        }
        chipRow.addView(
            div,
            LayoutParams(strokePx, dp(24)).apply {
                marginStart = dp(2)
                marginEnd = dp(5)
            },
        )
        return div
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    companion object {
        private const val WORD_NONE = 0
        private const val WORD_INSIDE = 1
        private const val WORD_START = 2
        private const val WORD_END = 3
    }
}
