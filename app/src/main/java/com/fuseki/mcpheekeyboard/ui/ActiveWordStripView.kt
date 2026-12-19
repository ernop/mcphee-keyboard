package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import com.fuseki.mcpheekeyboard.clipboard.ClipThumbnailCache
import com.fuseki.mcpheekeyboard.clipboard.PhraseItem
import com.fuseki.mcpheekeyboard.knowledge.PersonalSnippet
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import java.util.Locale

/**
 * Row 3 (40dp) directly above the keys, dedicated strictly to the word currently being typed:
 * active-word completions/fixes, compact `↑X` capitalization for unknown lowercase names,
 * cross-space merges, personal snippets/phrases, inline `+ word` dictionary add, swipe
 * alternatives, between-word next-word predictions, or recent clips when the field is truly empty.
 *
 * Full-message McPhee review issues live exclusively in Row 2 ([McpheeStripView]) so live typing
 * and start-to-end document fixes never compete for the same strip.
 */
class ActiveWordStripView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onSwipeAlternativeClicked(word: String, generation: Long)
        fun onActiveSuggestionClicked(suggestion: TapSuggestion, generation: Long)
        fun onCapitalizeActiveWord(word: String, generation: Long)
        fun onAddActiveWordToDict(word: String, generation: Long)
        fun onNextWordClicked(word: String, generation: Long)
        fun onPhraseShortcutClicked(phrase: PhraseItem, generation: Long)
        fun onPersonalSnippetClicked(snippet: PersonalSnippet, generation: Long)
        fun onCrossSpaceMergeClicked(prevWord: String, currentWord: String, merged: String, generation: Long)
        fun onClipChipClicked(clip: ClipItem)
        fun onOpenSynonymsForWord(word: String) {}
    }

    var listener: Listener? = null

    private class PooledSlot(
        val view: TextView,
        val bg: GradientDrawable,
        var onClick: (() -> Unit)? = null,
        var isBold: Boolean = false,
        var lastBgColor: Int = 0,
        var lastFgColor: Int = 0,
        var lastStrokeColor: Int = 0,
        var lastStrokeWidth: Int = -1,
        var lastThumbPath: String? = null,
    )

    private val chipScroll: HorizontalScrollView
    private val chipRow: LinearLayout
    private val chipPool = ArrayList<PooledSlot>(10)

    private val density = resources.displayMetrics.density
    private val bgStrip = ContextCompat.getColor(context, R.color.toolbar_background)
    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val btnSurface = ContextCompat.getColor(context, R.color.key_background)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val swipeCandidateBg = ContextCompat.getColor(context, R.color.swipe_candidate_bg)
    private val keyBorderColor = ContextCompat.getColor(context, R.color.key_border)
    private val unknownBg = ContextCompat.getColor(context, R.color.mcphee_unknown_bg)
    private val capsBg = ContextCompat.getColor(context, R.color.mcphee_caps_bg)

    private val cornerPx = dp(7).toFloat()
    private val strokeThinPx = dp(1).coerceAtLeast(1)
    private val strokeHighlightPx = dp(1.5f).coerceAtLeast(1)
    private val chipPadH = dp(12)
    private val chipHeightPx = dp(42)
    private val chipMarginEndPx = dp(5)

    private data class RenderSignature(
        val fieldDisabledReason: String?,
        val swipeAlternatives: List<String>,
        val activeSuggestions: List<TapSuggestion>,
        val activeWord: String?,
        val activeWordIsUnknown: Boolean,
        val suggestionGeneration: Long,
        val nextWordPredictions: List<String>,
        val matchingPhrases: List<PhraseItem>,
        val matchingSnippets: List<PersonalSnippet>,
        val crossSpaceMerge: Triple<String, String, String>?,
        val allowClipStripChips: Boolean,
        val recentClips: List<ClipItem>,
        val selectedWordForSynonyms: String?,
    )

    private var lastScrollKey: Pair<String?, String?>? = null
    private var lastRenderSignature: RenderSignature? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(bgStrip)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(48))

        chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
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
            setBackgroundColor(keyBorderColor)
        }
        addView(divider, LayoutParams(LayoutParams.MATCH_PARENT, strokeThinPx))

        repeat(INITIAL_POOL_SIZE) { createPooledSlot() }
    }

    fun render(
        fieldDisabledReason: String?,
        swipeAlternatives: List<String>,
        activeSuggestions: List<TapSuggestion>,
        activeWord: String?,
        activeWordIsUnknown: Boolean,
        suggestionGeneration: Long,
        nextWordPredictions: List<String>,
        matchingPhrases: List<PhraseItem>,
        crossSpaceMerge: Triple<String, String, String>?,
        allowClipStripChips: Boolean,
        recentClips: List<ClipItem>,
        matchingSnippets: List<PersonalSnippet> = emptyList(),
        selectedWordForSynonyms: String? = null,
    ) {
        val signature = RenderSignature(
            fieldDisabledReason = fieldDisabledReason,
            swipeAlternatives = swipeAlternatives,
            activeSuggestions = activeSuggestions,
            activeWord = activeWord,
            activeWordIsUnknown = activeWordIsUnknown,
            suggestionGeneration = suggestionGeneration,
            nextWordPredictions = nextWordPredictions,
            matchingPhrases = matchingPhrases,
            matchingSnippets = matchingSnippets,
            crossSpaceMerge = crossSpaceMerge,
            allowClipStripChips = allowClipStripChips,
            recentClips = recentClips,
            selectedWordForSynonyms = selectedWordForSynonyms,
        )
        if (signature == lastRenderSignature) return
        lastRenderSignature = signature

        val scrollKey = activeWord to swipeAlternatives.firstOrNull()
        val shouldResetScroll = scrollKey != lastScrollKey
        lastScrollKey = scrollKey

        var used = 0
        val compactSlotFlags = BooleanArray(MAX_CHIPS)

        fun bindChip(
            label: String,
            bgColor: Int,
            fgColor: Int,
            bold: Boolean,
            highlighted: Boolean = false,
            strokeColor: Int? = null,
            padH: Int = chipPadH,
            compact: Boolean = false,
            thumbImagePath: String? = null,
            onClick: () -> Unit,
        ) {
            if (used >= MAX_CHIPS) return
            val slotIdx = used++
            compactSlotFlags[slotIdx] = compact
            val slot = acquireSlot(slotIdx)
            val tv = slot.view
            if (tv.paddingLeft != padH || tv.paddingRight != padH) {
                tv.setPadding(padH, 0, padH, 0)
            }
            if (slot.lastThumbPath != thumbImagePath) {
                slot.lastThumbPath = thumbImagePath
                val bmp = if (!thumbImagePath.isNullOrBlank()) {
                    ClipThumbnailCache.getOrDecode(thumbImagePath, dp(34))
                } else {
                    null
                }
                if (bmp != null) {
                    val thumbH = dp(32)
                    val thumbW = ((bmp.width.toFloat() / bmp.height.coerceAtLeast(1)) * thumbH)
                        .toInt().coerceIn(dp(24), dp(54))
                    val drawable = BitmapDrawable(resources, bmp).apply {
                        setBounds(0, 0, thumbW, thumbH)
                    }
                    tv.setCompoundDrawablesRelative(drawable, null, null, null)
                    tv.compoundDrawablePadding = dp(6)
                } else {
                    tv.setCompoundDrawablesRelative(null, null, null, null)
                    tv.compoundDrawablePadding = 0
                }
            }
            if (tv.text?.toString() != label) {
                tv.text = label
            }
            if (slot.isBold != bold) {
                slot.isBold = bold
                tv.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            if (slot.lastFgColor != fgColor) {
                slot.lastFgColor = fgColor
                tv.setTextColor(fgColor)
            }
            val targetStrokeWidth = when {
                highlighted -> strokeHighlightPx
                strokeColor != null -> strokeThinPx
                else -> 0
            }
            val targetStrokeColor = when {
                highlighted -> accentColor
                strokeColor != null -> strokeColor
                else -> 0
            }
            if (slot.lastBgColor != bgColor) {
                slot.lastBgColor = bgColor
                slot.bg.setColor(bgColor)
            }
            if (slot.lastStrokeWidth != targetStrokeWidth || slot.lastStrokeColor != targetStrokeColor) {
                slot.lastStrokeWidth = targetStrokeWidth
                slot.lastStrokeColor = targetStrokeColor
                slot.bg.setStroke(targetStrokeWidth, targetStrokeColor)
            }
            slot.onClick = onClick
            if (tv.visibility != View.VISIBLE) {
                tv.visibility = View.VISIBLE
            }
        }

        fun finishSlots() {
            // Stretch active autocomplete/prediction buttons to fill 100% of strip width when <= 5 chips fit comfortably;
            // keep compact utility chips (e.g. `↑B`) compact so main suggestion targets stay large.
            val stretchToFill = used in 1..5
            for (i in 0 until used) {
                val tv = chipPool[i].view
                val lp = tv.layoutParams as LayoutParams
                val wantCompact = compactSlotFlags[i]
                val targetWeight = if (stretchToFill && !wantCompact) 1f else 0f
                val targetMarginEnd = if (i == used - 1) 0 else chipMarginEndPx
                val targetMinW = if (wantCompact) dp(44) else dp(68)
                if (tv.minWidth != targetMinW) tv.minWidth = targetMinW
                if (lp.weight != targetWeight || lp.marginEnd != targetMarginEnd) {
                    lp.width = LayoutParams.WRAP_CONTENT
                    lp.height = chipHeightPx
                    lp.weight = targetWeight
                    lp.marginEnd = targetMarginEnd
                    tv.layoutParams = lp
                }
            }
            for (i in used until chipPool.size) {
                val slot = chipPool[i]
                slot.onClick = null
                if (slot.view.visibility != View.GONE) {
                    slot.view.visibility = View.GONE
                }
            }
        }

        val boundGen = suggestionGeneration

        if (swipeAlternatives.isNotEmpty()) {
            // Best alternative on the right for right-thumb reach.
            for (word in swipeAlternatives.asReversed()) {
                bindChip(word, swipeCandidateBg, textPrimary, bold = false) {
                    listener?.onSwipeAlternativeClicked(word, boundGen)
                }
            }
            finishSlots()
            if (shouldResetScroll) chipScroll.post { chipScroll.fullScroll(View.FOCUS_RIGHT) }
            return
        }

        if (fieldDisabledReason != null) {
            finishSlots()
            return
        }

        val curActive = activeWord
        if (curActive != null) {
            // Place secondary actions (dict add, phrases, cross-space, snippets, ↑X) to the LEFT
            // and render active suggestions ascending toward the RIGHT so rank 0 (best suggestion)
            // always sits at the far right edge under the dominant right thumb.
            if (
                activeWordIsUnknown &&
                curActive.length >= 3 &&
                curActive.all { it.isLetter() || it == '\'' || it == '\u2019' }
            ) {
                bindChip(
                    label = "+ $curActive",
                    bgColor = unknownBg,
                    fgColor = textPrimary,
                    bold = false,
                    strokeColor = keyBorderColor,
                ) {
                    listener?.onAddActiveWordToDict(curActive, boundGen)
                }
            }

            for (phrase in matchingPhrases.take(2)) {
                bindChip(
                    label = "\u21b3 ${phrase.preview(22)}",
                    bgColor = swipeCandidateBg,
                    fgColor = textPrimary,
                    bold = false,
                    strokeColor = accentColor,
                ) {
                    listener?.onPhraseShortcutClicked(phrase, boundGen)
                }
            }

            if (crossSpaceMerge != null) {
                bindChip(
                    label = "${crossSpaceMerge.first} ${crossSpaceMerge.second}\u2192${crossSpaceMerge.third}",
                    bgColor = swipeCandidateBg,
                    fgColor = textPrimary,
                    bold = true,
                    highlighted = true,
                ) {
                    listener?.onCrossSpaceMergeClicked(
                        crossSpaceMerge.first,
                        crossSpaceMerge.second,
                        crossSpaceMerge.third,
                        boundGen,
                    )
                }
            }

            // Explicit 1-tap personal snippets (never auto-inserted; private snippets filtered by FieldPolicy).
            for (snippet in matchingSnippets.take(2)) {
                val prefixIcon = if (snippet.isPrivate) "\uD83D\uDD12 " else "\u21b3 "
                bindChip(
                    label = prefixIcon + snippet.chipDisplayLabel(),
                    bgColor = swipeCandidateBg,
                    fgColor = textPrimary,
                    bold = snippet.pinned,
                    strokeColor = accentColor,
                ) {
                    listener?.onPersonalSnippetClicked(snippet, boundGen)
                }
            }

            val capLabel = if (activeWordIsUnknown) TextEditPlanner.capitalizeChipLabel(curActive) else null
            val titledWord = if (capLabel != null) curActive.replaceFirstChar { it.titlecase(Locale.US) } else null
            val showCapChip = capLabel != null &&
                activeSuggestions.take(2).none { it.word == titledWord }

            // Reversed order: [rank N-1 ... rank 2] [↑X] [rank 1] [rank 0 (best, far right)]
            val revIndices = activeSuggestions.indices.reversed().toList()
            var capEmitted = false
            for (idx in revIndices) {
                if (showCapChip && !capEmitted && idx <= 1) {
                    capEmitted = true
                    bindChip(
                        label = capLabel,
                        bgColor = capsBg,
                        fgColor = textPrimary,
                        bold = true,
                        strokeColor = keyBorderColor,
                        padH = dp(10),
                        compact = true,
                    ) {
                        listener?.onCapitalizeActiveWord(curActive, boundGen)
                    }
                }
                val sug = activeSuggestions[idx]
                val isAutoTop = idx == 0 && sug.autoCommit
                val bg = if (isAutoTop) swipeCandidateBg else btnSurface
                val border = if (!isAutoTop) keyBorderColor else null
                bindChip(
                    label = sug.word,
                    bgColor = bg,
                    fgColor = textPrimary,
                    bold = (idx == 0),
                    highlighted = isAutoTop,
                    strokeColor = border,
                ) {
                    listener?.onActiveSuggestionClicked(sug, boundGen)
                }
            }
            if (showCapChip && !capEmitted) {
                bindChip(
                    label = capLabel,
                    bgColor = capsBg,
                    fgColor = textPrimary,
                    bold = true,
                    strokeColor = keyBorderColor,
                    padH = dp(10),
                    compact = true,
                ) {
                    listener?.onCapitalizeActiveWord(curActive, boundGen)
                }
            }
        } else if (!selectedWordForSynonyms.isNullOrBlank()) {
            bindChip(
                label = "Synonyms: $selectedWordForSynonyms",
                bgColor = swipeCandidateBg,
                fgColor = textPrimary,
                bold = true,
                strokeColor = accentColor,
            ) {
                listener?.onOpenSynonymsForWord(selectedWordForSynonyms)
            }
        } else if (nextWordPredictions.isNotEmpty()) {
            // Rank-0 next-word prediction sits on the far right for right-thumb reach.
            for (nextWord in nextWordPredictions.take(3).asReversed()) {
                bindChip(
                    label = nextWord,
                    bgColor = btnSurface,
                    fgColor = textPrimary,
                    bold = (nextWord == nextWordPredictions.first()),
                    strokeColor = keyBorderColor,
                ) {
                    listener?.onNextWordClicked(nextWord, boundGen)
                }
            }
        } else if (allowClipStripChips && recentClips.isNotEmpty()) {
            for (clip in recentClips.take(3)) {
                if (clip.isImage) {
                    val label = (if (clip.isPinned) "\u2605 " else "") + "Paste image"
                    bindChip(
                        label = label,
                        bgColor = btnSurface,
                        fgColor = textPrimary,
                        bold = false,
                        strokeColor = accentColor,
                        padH = dp(8),
                        thumbImagePath = clip.imagePath,
                    ) {
                        listener?.onClipChipClicked(clip)
                    }
                } else {
                    val maxLen = if (clip.category == ClipItem.CATEGORY_URL) 20 else 26
                    val label = (if (clip.isPinned) "\u2605 " else "") + clip.preview(maxLen)
                    bindChip(label, btnSurface, textSecondary, bold = false, strokeColor = keyBorderColor) {
                        listener?.onClipChipClicked(clip)
                    }
                }
            }
        }

        finishSlots()
        if (shouldResetScroll) {
            chipScroll.post { chipScroll.fullScroll(View.FOCUS_RIGHT) }
        }
    }

    private fun acquireSlot(index: Int): PooledSlot {
        while (chipPool.size <= index) {
            createPooledSlot()
        }
        return chipPool[index]
    }

    private fun createPooledSlot(): PooledSlot {
        val bg = GradientDrawable().apply { cornerRadius = cornerPx }
        lateinit var slot: PooledSlot
        val tv = TextView(context).apply {
            textSize = 16.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT
            gravity = Gravity.CENTER
            setPadding(chipPadH, 0, chipPadH, 0)
            minWidth = dp(68)
            background = bg
            visibility = View.GONE
            setOnClickListener { slot.onClick?.invoke() }
        }
        slot = PooledSlot(view = tv, bg = bg)
        chipPool.add(slot)
        chipRow.addView(
            tv,
            LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                marginEnd = chipMarginEndPx
            },
        )
        return slot
    }

    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dp(v: Float): Int = (v * density).toInt()

    companion object {
        private const val INITIAL_POOL_SIZE = 8
        private const val MAX_CHIPS = 14
    }
}
