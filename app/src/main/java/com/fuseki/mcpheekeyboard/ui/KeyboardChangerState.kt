package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.PrefsStore

/**
 * Pure-Kotlin state & navigation helpers for the live stateful [LayoutSwitcherBarView].
 * Keeps design stepping, A/B swap resolution, grouping, and summary copy deterministic and unit-tested.
 */
object KeyboardChangerState {

    data class Snapshot(
        val design: PrefsStore.QwertyDesign,
        val previousDesign: PrefsStore.QwertyDesign?,
        val heightPreset: PrefsStore.HeightPreset,
        val numberRowEnabled: Boolean,
        val touchAdaptMode: PrefsStore.TouchAdaptMode,
        val slideTypingEnabled: Boolean,
        val autoCorrectEnabled: Boolean,
        val autoCapEnabled: Boolean,
        val hapticsEnabled: Boolean,
    ) {
        val swapTarget: PrefsStore.QwertyDesign?
            get() = swapTargetFor(design, previousDesign)
    }

    fun orderedDesigns(): List<PrefsStore.QwertyDesign> = PrefsStore.QwertyDesign.entries

    fun designGroups(): Pair<List<PrefsStore.QwertyDesign>, List<PrefsStore.QwertyDesign>> {
        val experimental = PrefsStore.QwertyDesign.entries.filter { it.isExperimental }
        val standard = PrefsStore.QwertyDesign.entries.filterNot { it.isExperimental }
        return experimental to standard
    }

    fun stepDesign(current: PrefsStore.QwertyDesign, delta: Int): PrefsStore.QwertyDesign {
        val all = orderedDesigns()
        val idx = all.indexOf(current).coerceAtLeast(0)
        val n = all.size
        val nextIdx = ((idx + delta) % n + n) % n
        return all[nextIdx]
    }

    fun swapTargetFor(
        current: PrefsStore.QwertyDesign,
        previous: PrefsStore.QwertyDesign?,
    ): PrefsStore.QwertyDesign? = previous?.takeIf { it != current }

    fun positionLabel(design: PrefsStore.QwertyDesign): String {
        val all = orderedDesigns()
        val idx = all.indexOf(design).coerceAtLeast(0) + 1
        return "$idx/${all.size}"
    }

    fun headerSummary(design: PrefsStore.QwertyDesign, slideTypingEnabled: Boolean): String {
        val swipeHint = when {
            !design.supportsQwertySwipe -> "Tap-only"
            slideTypingEnabled -> "Swipe ON"
            else -> "Swipe OFF"
        }
        return "${design.shortLabel} (${positionLabel(design)}) \u00b7 ${design.summary} \u00b7 $swipeHint"
    }
}
