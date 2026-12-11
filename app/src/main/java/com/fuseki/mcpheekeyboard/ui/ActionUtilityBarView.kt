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
 * Compact 34dp utility bar anchored directly above the McPhee strip providing top-level
 * field selection/clipboard/clear actions and word-scoped navigation/deletion chips.
 */
class ActionUtilityBarView(context: Context) : LinearLayout(context) {

    interface Listener {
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
    private val destructiveBg = ContextCompat.getColor(context, R.color.mcphee_misspelled_bg)
    private val copiedBg = ContextCompat.getColor(context, R.color.swipe_candidate_bg)
    private val copiedText = ContextCompat.getColor(context, R.color.success)

    private var lastWordStateKey: Int = -1
    private var lastAllowClipboardActions: Boolean? = null
    private var lastShowCopiedFeedback: Boolean? = null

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
            showCopiedFeedback == lastShowCopiedFeedback
        ) {
            return
        }
        val wordStateChanged = wordStateKey != lastWordStateKey
        lastWordStateKey = wordStateKey
        lastAllowClipboardActions = allowClipboardActions
        lastShowCopiedFeedback = showCopiedFeedback

        chipRow.removeAllViews()

        when (wordStateKey) {
            WORD_INSIDE -> {
                addNeutralChip("\u2192End") { listener?.onJumpWordEnd() }
                addDestructiveChip("Del word") { listener?.onDeleteWholeWord() }
                addDestructiveChip("Del \u2190w") { listener?.onDeleteWordBeforeCursor() }
                addDestructiveChip("Del w\u2192") { listener?.onDeleteWordAfterCursor() }
                addDivider()
                addFieldChips(allowClipboardActions, showCopiedFeedback)
            }
            WORD_START -> {
                addNeutralChip("\u2192End") { listener?.onJumpWordEnd() }
                addDestructiveChip("Del word") { listener?.onDeleteWholeWord() }
                addDivider()
                addFieldChips(allowClipboardActions, showCopiedFeedback)
            }
            WORD_END -> {
                addFieldChips(allowClipboardActions, showCopiedFeedback)
                addDivider()
                addDestructiveChip("Del word") { listener?.onDeleteWholeWord() }
            }
            else -> {
                addFieldChips(allowClipboardActions, showCopiedFeedback)
            }
        }

        if (wordStateChanged) {
            chipScroll.scrollTo(0, 0)
        }
    }

    private fun addFieldChips(allowClipboardActions: Boolean, showCopiedFeedback: Boolean) {
        addNeutralChip("Select all") { listener?.onSelectAll() }
        if (allowClipboardActions) {
            addDestructiveChip("Cut all") { listener?.onCutAll() }
            if (showCopiedFeedback) {
                addChip("Copied \u2713", copiedBg, copiedText) { listener?.onCopyAll() }
            } else {
                addNeutralChip("Copy all") { listener?.onCopyAll() }
            }
        }
        addDestructiveChip("Clear") { listener?.onClearAll() }
    }

    private fun addNeutralChip(label: String, onClick: () -> Unit) {
        addChip(label, btnSurface, textPrimary, onClick)
    }

    private fun addDestructiveChip(label: String, onClick: () -> Unit) {
        addChip(label, destructiveBg, textPrimary, onClick)
    }

    private fun addChip(label: String, bgColor: Int, fgColor: Int, onClick: () -> Unit) {
        val chip = TextView(context).apply {
            text = label
            textSize = 11.5f
            maxLines = 1
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(fgColor)
            setPadding(dp(8), 0, dp(8), 0)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(5).toFloat()
                setStroke(dp(1).coerceAtLeast(1), borderColor)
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
                marginStart = dp(2)
                marginEnd = dp(6)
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
