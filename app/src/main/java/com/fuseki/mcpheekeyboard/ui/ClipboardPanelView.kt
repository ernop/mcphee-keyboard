package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import com.fuseki.mcpheekeyboard.clipboard.ClipThumbnailCache
import com.fuseki.mcpheekeyboard.clipboard.PhraseItem

/**
 * In-keyboard Clipboard & Personal Phrases drawer (replaces keys when open).
 *
 * - Clips tab: keeps ALL clips, aggregates repeated URL clips by host (`github.com (3)`),
 *   applies smart shortened URL/text previews, and offers 1-tap paste / pin / delete.
 * - Phrases tab: 1-tap insert of saved personal phrases plus 1-tap `+ Save field` and
 *   `+ Save clip` buttons so saving reusable snippets never needs leaving the keyboard.
 */
class ClipboardPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onCloseClipboardPanel()
        fun onPasteClip(clip: ClipItem)
        fun onTogglePinClip(clip: ClipItem)
        fun onDeleteClip(clip: ClipItem)
        fun onClearUnpinnedClips()
        fun onOpenFullHistory()
        fun onInsertPhrase(phrase: PhraseItem)
        fun onSaveFieldAsPhrase()
        fun onSaveLatestClipAsPhrase()
        fun onTogglePinPhrase(phrase: PhraseItem)
        fun onDeletePhrase(phrase: PhraseItem)
    }

    enum class Tab { CLIPS, PHRASES }

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private val bgColor = ContextCompat.getColor(context, R.color.keyboard_background)
    private val cardColor = ContextCompat.getColor(context, R.color.key_background)
    private val pinnedColor = ContextCompat.getColor(context, R.color.clip_item_pinned)
    private val specialColor = ContextCompat.getColor(context, R.color.key_special_background)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val dangerColor = ContextCompat.getColor(context, R.color.error)
    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val textOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)

    private val clipsTabBtn: TextView
    private val phrasesTabBtn: TextView
    private val searchAllBtn: TextView
    private val clearBtn: TextView
    private val saveFieldBtn: TextView
    private val saveClipBtn: TextView
    private val listContainer: LinearLayout
    private val listScroll: ScrollView

    private var activeTab: Tab = Tab.CLIPS
    private var targetHeightPx: Int = dp(240)
    private var currentClips: List<ClipItem> = emptyList()
    private var currentPhrases: List<PhraseItem> = emptyList()
    private val expandedDomains = HashSet<String>()
    private var dirty: Boolean = true
    private var clearArmed: Boolean = false
    private val disarmClearRunnable = Runnable { disarmClearConfirmation() }

    init {
        orientation = VERTICAL
        setBackgroundColor(bgColor)
        setPadding(dp(6), dp(4), dp(6), dp(6))

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(makeBtn("Keys", specialColor) {
            disarmClearConfirmation()
            listener?.onCloseClipboardPanel()
        }, btnParams(dp(5)))
        clipsTabBtn = makeBtn("Clips", accentColor, textOnAccent) { openTab(Tab.CLIPS) }
        topRow.addView(clipsTabBtn, btnParams(dp(4)))
        phrasesTabBtn = makeBtn("Phrases", cardColor) { openTab(Tab.PHRASES) }
        topRow.addView(phrasesTabBtn, btnParams(dp(4)))
        topRow.addView(View(context), LayoutParams(0, 1, 1f))

        searchAllBtn = makeBtn("Search", cardColor) {
            disarmClearConfirmation()
            listener?.onOpenFullHistory()
        }
        topRow.addView(searchAllBtn, btnParams(dp(4)))
        clearBtn = makeBtn("Clear", specialColor) { handleClearButtonTap() }
        topRow.addView(clearBtn, btnParams(0))

        saveFieldBtn = makeBtn("+ Field", accentColor, textOnAccent) { listener?.onSaveFieldAsPhrase() }.apply {
            visibility = View.GONE
        }
        topRow.addView(saveFieldBtn, btnParams(dp(4)))
        saveClipBtn = makeBtn("+ Clip", cardColor) { listener?.onSaveLatestClipAsPhrase() }.apply {
            visibility = View.GONE
        }
        topRow.addView(saveClipBtn, btnParams(0))

        addView(topRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))

        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        listScroll = ScrollView(context).apply {
            addView(listContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(listScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun openTab(tab: Tab) {
        disarmClearConfirmation()
        activeTab = tab
        renderBody()
        showNewest()
    }

    /** The lists have the newest entry at their beginning, below the pinned ones. */
    private fun showNewest() = listScroll.scrollTo(0, 0)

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
        if (visibility != View.VISIBLE) {
            disarmClearConfirmation()
        }
        if (!wasVisible && visibility == View.VISIBLE) {
            if (dirty) renderBody()
            showNewest()
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(disarmClearRunnable)
        clearArmed = false
        super.onDetachedFromWindow()
    }

    private fun handleClearButtonTap() {
        if (currentClips.none { !it.isPinned }) return
        if (!clearArmed) {
            clearArmed = true
            clearBtn.text = "Confirm?"
            styleBtn(clearBtn, dangerColor, textOnAccent)
            removeCallbacks(disarmClearRunnable)
            postDelayed(disarmClearRunnable, CLEAR_CONFIRM_TIMEOUT_MS)
            return
        }
        disarmClearConfirmation()
        listener?.onClearUnpinnedClips()
    }

    private fun disarmClearConfirmation() {
        removeCallbacks(disarmClearRunnable)
        if (!clearArmed) return
        clearArmed = false
        clearBtn.text = "Clear"
        styleBtn(clearBtn, specialColor, textPrimary)
    }

    fun updateClips(clips: List<ClipItem>) {
        if (clips == currentClips && !dirty) return
        currentClips = clips
        dirty = true
        if (visibility == View.VISIBLE) {
            renderBody()
        }
    }

    fun updatePhrases(phrases: List<PhraseItem>) {
        if (phrases == currentPhrases && !dirty) return
        currentPhrases = phrases
        dirty = true
        if (visibility == View.VISIBLE) {
            renderBody()
        }
    }

    private fun renderBody() {
        dirty = false
        val isClips = activeTab == Tab.CLIPS
        clipsTabBtn.text = if (currentClips.isNotEmpty()) "Clips (${currentClips.size})" else "Clips"
        phrasesTabBtn.text = if (currentPhrases.isNotEmpty()) "Phrases (${currentPhrases.size})" else "Phrases"
        styleBtn(clipsTabBtn, if (isClips) accentColor else cardColor, if (isClips) textOnAccent else textPrimary)
        styleBtn(phrasesTabBtn, if (!isClips) accentColor else cardColor, if (!isClips) textOnAccent else textPrimary)

        searchAllBtn.visibility = if (isClips) View.VISIBLE else View.GONE
        clearBtn.visibility = if (isClips) View.VISIBLE else View.GONE
        saveFieldBtn.visibility = if (!isClips) View.VISIBLE else View.GONE
        saveClipBtn.visibility = if (!isClips) View.VISIBLE else View.GONE

        listContainer.removeAllViews()
        if (isClips) {
            renderClipsList()
        } else {
            renderPhrasesList()
        }
    }

    private fun renderClipsList() {
        val clips = currentClips
        if (clips.isEmpty()) {
            listContainer.addView(makeEmptyNote("Clipboard history is empty. Copy text anywhere to save it here."))
            return
        }

        val entries = ClipItem.groupForDrawer(clips)
        for (entry in entries) {
            when (entry) {
                is ClipItem.ClipDisplayEntry.Single -> {
                    listContainer.addView(buildClipCard(entry.clip, indented = false), cardLayoutParams())
                }
                is ClipItem.ClipDisplayEntry.DomainGroup -> {
                    val expanded = entry.host in expandedDomains
                    val newest = entry.clips.first()
                    val header = LinearLayout(context).apply {
                        orientation = HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                        background = GradientDrawable().apply {
                            setColor(specialColor)
                            cornerRadius = dp(6).toFloat()
                        }
                        setOnClickListener {
                            if (expanded) expandedDomains.remove(entry.host) else expandedDomains.add(entry.host)
                            renderBody()
                        }
                    }
                    val textCol = LinearLayout(context).apply { orientation = VERTICAL }
                    textCol.addView(TextView(context).apply {
                        text = "${entry.host} (${entry.clips.size})  ${if (expanded) "\u25b4" else "\u25be"}"
                        setTextColor(textPrimary)
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    textCol.addView(TextView(context).apply {
                        text = newest.pathPreview(32)
                        setTextColor(textSecondary)
                        textSize = 11.5f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    header.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    header.addView(
                        makeBtn("Paste latest", cardColor) { listener?.onPasteClip(newest) },
                        btnParams(0),
                    )
                    listContainer.addView(header, cardLayoutParams())

                    if (expanded) {
                        for (child in entry.clips) {
                            listContainer.addView(buildClipCard(child, indented = true), cardLayoutParams())
                        }
                    }
                }
            }
        }
    }

    private fun buildClipCard(clip: ClipItem, indented: Boolean): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(if (indented) 14 else 8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(if (clip.isPinned) pinnedColor else cardColor)
                cornerRadius = dp(6).toFloat()
            }
            setOnClickListener { listener?.onPasteClip(clip) }
        }

        val isUrl = clip.category == ClipItem.CATEGORY_URL
        if (clip.isImage) {
            val thumbBmp = ClipThumbnailCache.getOrDecode(clip.imagePath, dp(52))
            if (thumbBmp != null) {
                val thumbView = ImageView(context).apply {
                    setImageBitmap(thumbBmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    background = GradientDrawable().apply {
                        cornerRadius = dp(5).toFloat()
                    }
                }
                row.addView(thumbView, LayoutParams(dp(46), dp(46)).apply {
                    marginEnd = dp(8)
                })
            }
        }
        val textCol = LinearLayout(context).apply { orientation = VERTICAL }
        textCol.addView(TextView(context).apply {
            text = when {
                clip.isImage -> clip.preview(40)
                isUrl && indented -> clip.pathPreview(32)
                else -> clip.preview(if (isUrl) 34 else 64)
            }
            setTextColor(textPrimary)
            textSize = 13.5f
            maxLines = if (isUrl || clip.isImage) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
        })
        textCol.addView(TextView(context).apply {
            text = if (clip.isImage) "Tap to insert image" else clip.metadataSummary()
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
        return row
    }

    private fun renderPhrasesList() {
        val phrases = currentPhrases
        if (phrases.isEmpty()) {
            listContainer.addView(
                makeEmptyNote("No personal phrases yet. Tap '+ Field' to save your current draft or '+ Clip' to save your latest copy."),
            )
            return
        }

        for (phrase in phrases) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(if (phrase.isPinned) pinnedColor else cardColor)
                    cornerRadius = dp(6).toFloat()
                }
                setOnClickListener { listener?.onInsertPhrase(phrase) }
            }

            val textCol = LinearLayout(context).apply { orientation = VERTICAL }
            textCol.addView(TextView(context).apply {
                text = phrase.preview(72)
                setTextColor(textPrimary)
                textSize = 13.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            val sub = buildString {
                if (phrase.shortcut.isNotEmpty()) {
                    append("shortcut: ${phrase.shortcut} \u00b7 ")
                }
                append("${phrase.body.length} chars")
            }
            textCol.addView(TextView(context).apply {
                text = sub
                setTextColor(textSecondary)
                textSize = 11f
            })
            row.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

            row.addView(
                makeBtn(if (phrase.isPinned) "Unpin" else "Pin", specialColor) {
                    listener?.onTogglePinPhrase(phrase)
                },
                btnParams(dp(4)),
            )
            row.addView(
                makeBtn("Del", bgColor) {
                    listener?.onDeletePhrase(phrase)
                },
                btnParams(0),
            )
            listContainer.addView(row, cardLayoutParams())
        }
    }

    private fun makeEmptyNote(msg: String): TextView = TextView(context).apply {
        text = msg
        setTextColor(textSecondary)
        textSize = 13f
        setPadding(dp(8), dp(16), dp(8), dp(16))
    }

    private fun makeBtn(label: String, bg: Int, fg: Int = textPrimary, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(5), dp(8), dp(5))
            styleBtn(this, bg, fg)
            setOnClickListener { onClick() }
        }
    }

    private fun styleBtn(tv: TextView, bg: Int, fg: Int) {
        tv.setTextColor(fg)
        tv.background = GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(5).toFloat()
        }
    }

    private fun cardLayoutParams(): LayoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(5)
    }

    private fun btnParams(marginEnd: Int): LayoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)).apply {
        this.marginEnd = marginEnd
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    companion object {
        private const val CLEAR_CONFIRM_TIMEOUT_MS = 3000L
    }
}
