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
 * 46dp utility bar anchored above the McPhee strip providing Undo, compact
 * cursor-word navigation/deletion symbols, and non-clashing field clipboard/clear controls.
 *
 * All child views and drawables are pre-allocated once in [init] and toggled via visibility
 * to avoid per-keystroke view inflation and GC churn during typing.
 */
class ActionUtilityBarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onUndoLastEdit()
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
    private val btnSurface = ContextCompat.getColor(context, R.color.key_background)
    private val destructiveText = ContextCompat.getColor(context, R.color.error)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val undoBg = ContextCompat.getColor(context, R.color.swipe_candidate_bg)
    private val copiedText = ContextCompat.getColor(context, R.color.success)
    private val strokePx = dp(1).coerceAtLeast(1)
    private val cornerPx = dp(7).toFloat()

    private val undoBtn: TextView
    private val undoDiv: View
    private val delBeforeBtn: TextView
    private val delWordBtn: TextView
    private val delAfterBtn: TextView
    private val jumpEndBtn: TextView
    private val wordDiv: View
    private val allBtn: TextView
    private val copyBtn: TextView
    private val copyBg: GradientDrawable
    private val cutBtn: TextView
    private val clearBtn: TextView

    private var lastWordStateKey: Int = -1
    private var lastAllowClipboardActions: Boolean? = null
    private var lastShowCopiedFeedback: Boolean? = null
    private var lastHasUndo: Boolean? = null
    private var lastUndoLabel: String? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(bgStrip)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(46))

        chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        addView(chipScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val divider = View(context).apply {
            setBackgroundColor(borderColor)
        }
        addView(divider, LayoutParams(LayoutParams.MATCH_PARENT, strokePx))

        undoBtn = createChip("\u21b6", "Undo last edit", undoBg, accentColor, accentColor) {
            listener?.onUndoLastEdit()
        }
        undoDiv = createDivider()

        delBeforeBtn = createChip("\u2190\u2715", "Delete before cursor in word", btnSurface, destructiveText, borderColor) {
            listener?.onDeleteWordBeforeCursor()
        }
        delWordBtn = createChip("\u2715w", "Delete whole word", btnSurface, destructiveText, borderColor) {
            listener?.onDeleteWholeWord()
        }
        delAfterBtn = createChip("\u2715\u2192", "Delete after cursor in word", btnSurface, destructiveText, borderColor) {
            listener?.onDeleteWordAfterCursor()
        }
        jumpEndBtn = createChip("\u2192|", "Move cursor to end of word", btnSurface, textPrimary, borderColor) {
            listener?.onJumpWordEnd()
        }
        wordDiv = createDivider()

        allBtn = createChip("All", "Select all", btnSurface, textPrimary, borderColor) {
            listener?.onSelectAll()
        }
        copyBg = makeChipDrawable(btnSurface, borderColor)
        copyBtn = createChipWithDrawable("Copy", "Copy all", copyBg, textPrimary) {
            listener?.onCopyAll()
        }
        cutBtn = createChip("Cut", "Cut all", btnSurface, destructiveText, borderColor) {
            listener?.onCutAll()
        }
        clearBtn = createChip("Clear", "Clear field without changing clipboard", btnSurface, destructiveText, borderColor) {
            listener?.onClearAll()
        }

        // Start with dynamic chips hidden until first render().
        undoBtn.visibility = View.GONE
        undoDiv.visibility = View.GONE
        delBeforeBtn.visibility = View.GONE
        delWordBtn.visibility = View.GONE
        delAfterBtn.visibility = View.GONE
        jumpEndBtn.visibility = View.GONE
        wordDiv.visibility = View.GONE
    }

    fun render(
        cursorWord: TextEditPlanner.CursorWordContext?,
        allowClipboardActions: Boolean,
        showCopiedFeedback: Boolean,
        hasUndo: Boolean = false,
        undoLabel: String? = null,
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
            undoLabel == lastUndoLabel
        ) {
            return
        }
        val layoutResetNeeded = wordStateKey != lastWordStateKey || hasUndo != lastHasUndo
        val copyChanged = allowClipboardActions != lastAllowClipboardActions || showCopiedFeedback != lastShowCopiedFeedback
        val undoChanged = hasUndo != lastHasUndo || undoLabel != lastUndoLabel
        val wordChanged = wordStateKey != lastWordStateKey

        lastWordStateKey = wordStateKey
        lastAllowClipboardActions = allowClipboardActions
        lastShowCopiedFeedback = showCopiedFeedback
        lastHasUndo = hasUndo
        lastUndoLabel = undoLabel

        if (undoChanged) {
            if (hasUndo) {
                val targetLabel = undoLabel ?: "\u21b6"
                if (undoBtn.text?.toString() != targetLabel) {
                    undoBtn.text = targetLabel
                }
                setVis(undoBtn, View.VISIBLE)
                setVis(undoDiv, View.VISIBLE)
            } else {
                setVis(undoBtn, View.GONE)
                setVis(undoDiv, View.GONE)
            }
        }

        if (wordChanged) {
            setVis(delBeforeBtn, if (wordStateKey == WORD_INSIDE) View.VISIBLE else View.GONE)
            setVis(delWordBtn, if (wordStateKey != WORD_NONE) View.VISIBLE else View.GONE)
            setVis(delAfterBtn, if (wordStateKey == WORD_INSIDE) View.VISIBLE else View.GONE)
            setVis(jumpEndBtn, if (wordStateKey == WORD_INSIDE || wordStateKey == WORD_START) View.VISIBLE else View.GONE)
            setVis(wordDiv, if (wordStateKey != WORD_NONE) View.VISIBLE else View.GONE)
        }

        if (copyChanged) {
            if (allowClipboardActions) {
                setVis(copyBtn, View.VISIBLE)
                setVis(cutBtn, View.VISIBLE)
                if (showCopiedFeedback) {
                    copyBtn.text = "Copied \u2713"
                    copyBtn.contentDescription = "Copied all text"
                    copyBtn.setTextColor(copiedText)
                    copyBg.setColor(undoBg)
                    copyBg.setStroke(strokePx, accentColor)
                } else {
                    copyBtn.text = "Copy"
                    copyBtn.contentDescription = "Copy all"
                    copyBtn.setTextColor(textPrimary)
                    copyBg.setColor(btnSurface)
                    copyBg.setStroke(strokePx, borderColor)
                }
            } else {
                setVis(copyBtn, View.GONE)
                setVis(cutBtn, View.GONE)
            }
        }

        if (layoutResetNeeded && chipScroll.scrollX != 0) {
            chipScroll.scrollTo(0, 0)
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
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(fgColor)
            setPadding(dp(11), 0, dp(11), 0)
            minWidth = dp(44)
            background = bg
            setOnClickListener { onClick() }
        }
        chipRow.addView(
            chip,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(38)).apply {
                marginEnd = dp(6)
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
                marginStart = dp(1)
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
