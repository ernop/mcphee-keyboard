package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.clipboard.ClipItem

/** In-keyboard clipboard drawer showing pinned and recent clips with pin/delete/clear actions. */
class ClipboardPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onCloseClipboardPanel()
        fun onPasteClip(clip: ClipItem)
        fun onTogglePinClip(clip: ClipItem)
        fun onDeleteClip(clip: ClipItem)
        fun onClearUnpinnedClips()
        fun onOpenFullHistory()
    }

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private val bgColor = ContextCompat.getColor(context, R.color.keyboard_background)
    private val cardColor = ContextCompat.getColor(context, R.color.key_background)
    private val pinnedColor = ContextCompat.getColor(context, R.color.clip_item_pinned)
    private val specialColor = ContextCompat.getColor(context, R.color.key_special_background)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val textOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)

    private val listContainer: LinearLayout
    private var targetHeightPx: Int = dp(220)
    private var currentClips: List<ClipItem> = emptyList()
    private var dirty: Boolean = true

    init {
        orientation = VERTICAL
        setBackgroundColor(bgColor)
        setPadding(dp(6), dp(4), dp(6), dp(6))

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(makeBtn("Keys", specialColor) { listener?.onCloseClipboardPanel() }, btnParams(dp(6)))
        topRow.addView(makeBtn("Search / All", cardColor) { listener?.onOpenFullHistory() }, btnParams(dp(6)))
        topRow.addView(View(context), LayoutParams(0, 1, 1f))
        topRow.addView(makeBtn("Clear", accentColor, textOnAccent) { listener?.onClearUnpinnedClips() }, btnParams(0))
        addView(topRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))

        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        val scroll = ScrollView(context).apply {
            addView(listContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun setPanelHeightPx(heightPx: Int) {
        if (heightPx > 0 && heightPx != targetHeightPx) {
            targetHeightPx = heightPx
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val exactHeightSpec = MeasureSpec.makeMeasureSpec(targetHeightPx, MeasureSpec.EXACTLY)
        super.onMeasure(widthMeasureSpec, exactHeightSpec)
    }

    override fun setVisibility(visibility: Int) {
        val wasVisible = this.visibility == View.VISIBLE
        super.setVisibility(visibility)
        if (!wasVisible && visibility == View.VISIBLE && dirty) {
            renderClips()
        }
    }

    fun updateClips(clips: List<ClipItem>) {
        if (clips == currentClips && !dirty) return
        currentClips = clips
        dirty = true
        if (visibility == View.VISIBLE) {
            renderClips()
        }
    }

    private fun renderClips() {
        dirty = false
        val clips = currentClips
        listContainer.removeAllViews()
        if (clips.isEmpty()) {
            listContainer.addView(TextView(context).apply {
                text = "Clipboard history is empty. Copy text anywhere to save it here."
                setTextColor(textSecondary)
                textSize = 13f
                setPadding(dp(8), dp(16), dp(8), dp(16))
            })
            return
        }

        for (clip in clips) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(if (clip.isPinned) pinnedColor else cardColor)
                    cornerRadius = dp(6).toFloat()
                }
                setOnClickListener { listener?.onPasteClip(clip) }
            }

            val textCol = LinearLayout(context).apply {
                orientation = VERTICAL
            }
            textCol.addView(TextView(context).apply {
                text = clip.preview(72)
                setTextColor(textPrimary)
                textSize = 13.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            textCol.addView(TextView(context).apply {
                text = "${clip.category.uppercase()} \u00b7 ${clip.content.length} chars"
                setTextColor(textSecondary)
                textSize = 11f
            })
            row.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

            row.addView(
                makeBtn(if (clip.isPinned) "Unpin" else "Pin", specialColor) {
                    listener?.onTogglePinClip(clip)
                },
                btnParams(dp(4)),
            )
            row.addView(
                makeBtn("Del", bgColor) {
                    listener?.onDeleteClip(clip)
                },
                btnParams(0),
            )

            listContainer.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5)
            })
        }
    }

    private fun makeBtn(label: String, bg: Int, fg: Int = textPrimary, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(fg)
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadius = dp(5).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun btnParams(marginEnd: Int): LayoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)).apply {
        this.marginEnd = marginEnd
    }

    private fun dp(v: Int): Int = (v * density).toInt()
}
