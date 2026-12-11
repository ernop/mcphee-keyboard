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
 * Compact 34dp utility bar anchored above the McPhee strip providing Undo, compact
 * cursor-word navigation/deletion symbols, and non-clashing field clipboard/clear controls.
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

    private var lastWordStateKey: Int = -1
    private var lastAllowClipboardActions: Boolean? = null
    private var lastShowCopiedFeedback: Boolean? = null
    private var lastHasUndo: Boolean? = null
    private var lastUndoLabel: String? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(bgStrip)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(34))

        chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(3), dp(6), dp(3))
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
        addView(divider, LayoutParams(LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)))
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
        lastWordStateKey = wordStateKey
        lastAllowClipboardActions = allowClipboardActions
        lastShowCopiedFeedback = showCopiedFeedback
        lastHasUndo = hasUndo
        lastUndoLabel = undoLabel

        chipRow.removeAllViews()

        if (hasUndo) {
            addChip(
                label = undoLabel ?: "\u21b6",
                description = "Undo last edit",
                bgColor = undoBg,
                fgColor = accentColor,
                strokeColor = accentColor,
            ) { listener?.onUndoLastEdit() }
            addDivider()
        }

        when (wordStateKey) {
            WORD_INSIDE -> {
                addDestructiveChip("\u2190\u2715", "Delete before cursor in word") {
                    listener?.onDeleteWordBeforeCursor()
                }
                addDestructiveChip("\u2715w", "Delete whole word") { listener?.onDeleteWholeWord() }
                addDestructiveChip("\u2715\u2192", "Delete after cursor in word") {
                    listener?.onDeleteWordAfterCursor()
                }
                addNeutralChip("\u2192|", "Move cursor to end of word") { listener?.onJumpWordEnd() }
                addDivider()
            }
            WORD_START -> {
                addDestructiveChip("\u2715w", "Delete whole word") { listener?.onDeleteWholeWord() }
                addNeutralChip("\u2192|", "Move cursor to end of word") { listener?.onJumpWordEnd() }
                addDivider()
            }
            WORD_END -> {
                addDestructiveChip("\u2715w", "Delete whole word") { listener?.onDeleteWholeWord() }
                addDivider()
            }
        }

        addFieldChips(allowClipboardActions, showCopiedFeedback)

        if (layoutResetNeeded) {
            chipScroll.scrollTo(0, 0)
        }
    }

    private fun addFieldChips(allowClipboardActions: Boolean, showCopiedFeedback: Boolean) {
        addNeutralChip("All", "Select all") { listener?.onSelectAll() }
        if (allowClipboardActions) {
            if (showCopiedFeedback) {
                addChip("Copied \u2713", "Copied all text", undoBg, copiedText, accentColor) {
                    listener?.onCopyAll()
                }
            } else {
                addNeutralChip("Copy", "Copy all") { listener?.onCopyAll() }
            }
            addDestructiveChip("Cut", "Cut all") { listener?.onCutAll() }
        }
        addDestructiveChip("Clear", "Clear field without changing clipboard") { listener?.onClearAll() }
    }

    private fun addNeutralChip(label: String, description: String, onClick: () -> Unit) {
        addChip(label, description, btnSurface, textPrimary, borderColor, onClick)
    }

    private fun addDestructiveChip(label: String, description: String, onClick: () -> Unit) {
        addChip(label, description, btnSurface, destructiveText, borderColor, onClick)
    }

    private fun addChip(
        label: String,
        description: String,
        bgColor: Int,
        fgColor: Int,
        strokeColor: Int = borderColor,
        onClick: () -> Unit,
    ) {
        val chip = TextView(context).apply {
            text = label
            contentDescription = description
            textSize = 11.5f
            maxLines = 1
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(fgColor)
            setPadding(dp(7), 0, dp(7), 0)
            minWidth = dp(30)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(5).toFloat()
                setStroke(dp(1).coerceAtLeast(1), strokeColor)
            }
            setOnClickListener { onClick() }
        }
        chipRow.addView(
            chip,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(26)).apply {
                marginEnd = dp(4)
            },
        )
    }

    private fun addDivider() {
        val div = View(context).apply {
            setBackgroundColor(borderColor)
        }
        chipRow.addView(
            div,
            LayoutParams(dp(1).coerceAtLeast(1), dp(18)).apply {
                marginStart = dp(1)
                marginEnd = dp(5)
            },
        )
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    companion object {
        private const val WORD_NONE = 0
        private const val WORD_INSIDE = 1
        private const val WORD_START = 2
        private const val WORD_END = 3
    }
}
