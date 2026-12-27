package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.telemetry.LayoutTelemetryStats
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-Kotlin state, geometry spec derivation, and telemetry formatting for the live stateful
 * [LayoutSwitcherBarView] and grouped Settings layout catalog. All key-size specs (`⌫`, `Del`,
 * rows, merged keys) derive from [KeyboardLayout] directly so displayed info never drifts.
 */
object KeyboardChangerState {

    data class Snapshot(
        val design: PrefsStore.QwertyDesign,
        val previousDesign: PrefsStore.QwertyDesign?,
        val heightPreset: PrefsStore.HeightPreset,
        val numberRowEnabled: Boolean,
        val showToolRow: Boolean = true,
        val showSuggestionRow: Boolean = true,
        val alphabeticalWithinKey: Boolean = false,
        val spreadKeyLetters: Boolean = false,
        val vowelAccentEnabled: Boolean = false,
        val muteRareLetters: Boolean = false,
        val alwaysUppercaseKeys: Boolean = false,
        val centerDotEnabled: Boolean = false,
        val toolRowHeightDp: Int = com.fuseki.mcpheekeyboard.board.FreeBoard.DEFAULT_TOOL_ROW_DP,
        val shiftUpLevelsArrows: Boolean = false,
        val shiftUpLevelsDelete: Boolean = false,
        val touchAdaptMode: PrefsStore.TouchAdaptMode,
        /** "Letters while typing", as set for boards of the kind of [design]. */
        val lettersFollow: Boolean,
        val slideTypingEnabled: Boolean,
        val autoCorrectEnabled: Boolean,
        val autoCapEnabled: Boolean,
        val hapticsEnabled: Boolean,
        val layoutStats: Map<String, LayoutTelemetryStats> = emptyMap(),
        val pinnedDesigns: List<PrefsStore.QwertyDesign> = activeDesigns(),
    ) {
        val swapTarget: PrefsStore.QwertyDesign?
            get() = swapTargetFor(design, previousDesign)

        val selectedStats: LayoutTelemetryStats?
            get() = layoutStats[design.id]

        /** Everyday quick-switch dock pills: pinned favorites plus the active layout if unpinned. */
        val dockDesigns: List<PrefsStore.QwertyDesign>
            get() {
                val base = pinnedDesigns.ifEmpty { activeDesigns() }
                return if (design in base) base else base + design
            }
    }

    /** What the rows of a layout say. A board without rows has neither these rows nor these widths; its other values hold. */
    data class DesignGeometrySpec(
        val rowCount: Int,
        val letterKeyCount: Int,
        val bkspWidthU: Float,
        val bkspRowPct: Int,
        val delWidthU: Float,
        val delRowPct: Int,
        val mergedPairs: List<String>,
        val hasTopLevelNav: Boolean,
    )

    fun orderedDesigns(): List<PrefsStore.QwertyDesign> = PrefsStore.QwertyDesign.entries

    fun activeDesigns(): List<PrefsStore.QwertyDesign> =
        PrefsStore.QwertyDesign.entries.filter { it.tier == PrefsStore.LayoutTier.ACTIVE }

    fun labDesigns(): List<PrefsStore.QwertyDesign> =
        PrefsStore.QwertyDesign.entries.filter { it.tier == PrefsStore.LayoutTier.LAB }

    fun designsByFamily(family: PrefsStore.LayoutFamily): List<PrefsStore.QwertyDesign> =
        PrefsStore.QwertyDesign.entries.filter { it.family == family }

    fun labSectionsByFamily(): List<Pair<PrefsStore.LayoutFamily, List<PrefsStore.QwertyDesign>>> =
        PrefsStore.LayoutFamily.entries.mapNotNull { family ->
            val items = labDesigns().filter { it.family == family }
            if (items.isEmpty()) null else family to items
        }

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

    /** Derives authoritative key-width and merged-key specs directly from [KeyboardLayout]. */
    fun geometrySpec(design: PrefsStore.QwertyDesign): DesignGeometrySpec {
        val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
        var bkspU = 0f
        var bkspPct = 0
        var delU = 0f
        var delPct = 0
        var letterKeys = 0
        val merged = ArrayList<String>(12)
        for (row in rows) {
            val rowSum = row.sumOf { it.width.toDouble() }.toFloat().coerceAtLeast(1f)
            for (k in row) {
                if (k.isLetterKey) letterKeys++
                when (k.code) {
                    KeyCode.DELETE -> {
                        bkspU = k.width
                        bkspPct = ((k.width / rowSum) * 100f).roundToInt()
                    }
                    KeyCode.FORWARD_DELETE -> {
                        delU = k.width
                        delPct = ((k.width / rowSum) * 100f).roundToInt()
                    }
                }
                if (k.mergedChars.length >= 2) {
                    merged.add(k.label)
                }
            }
        }
        return DesignGeometrySpec(
            rowCount = rows.size,
            letterKeyCount = letterKeys,
            bkspWidthU = bkspU,
            bkspRowPct = bkspPct,
            delWidthU = delU,
            delRowPct = delPct,
            mergedPairs = merged,
            hasTopLevelNav = design.hasTopLevelNav,
        )
    }

    fun headerSummary(design: PrefsStore.QwertyDesign, slideTypingEnabled: Boolean): String {
        val tierTag = if (design.tier == PrefsStore.LayoutTier.LAB) "Lab" else design.family.label
        val swipeHint = when {
            !design.supportsQwertySwipe -> "Tap"
            slideTypingEnabled -> "Swipe"
            else -> "No Swipe"
        }
        return "${design.shortLabel} \u00b7 $tierTag \u00b7 $swipeHint"
    }

    /** Line 1 of the Chooser details card: authoritative geometry & design details. */
    fun detailsLine(design: PrefsStore.QwertyDesign): String {
        val spec = geometrySpec(design)
        val parts = ArrayList<String>(5)
        parts.add(design.summary)
        if (design.board != null) {
            parts.add("${design.board.height} key heights")
        } else {
            parts.add("${spec.rowCount} rows")
            parts.add("\u232b ${formatUnits(spec.bkspWidthU)}u (${spec.bkspRowPct}%)")
            parts.add("Del ${formatUnits(spec.delWidthU)}u (${spec.delRowPct}%)")
        }
        if (spec.mergedPairs.isNotEmpty()) {
            parts.add("Merged: ${spec.mergedPairs.joinToString(" ")}")
        }
        return parts.joinToString(" \u00b7 ")
    }

    /** Line 2 of the Chooser details card: real per-layout telemetry stats (never fabricated). */
    fun statsLine(stats: LayoutTelemetryStats?): String {
        if (stats == null || (stats.taps == 0 && stats.swipes == 0 && stats.sessions == 0)) {
            return "Stats: no recorded sessions yet on this layout"
        }
        val parts = ArrayList<String>(6)
        parts.add("${stats.taps} taps")
        val bkspPct = stats.backspaceRatePct
        if (bkspPct != null) {
            parts.add(String.format(Locale.US, "\u232b %.1f%% (%d)", bkspPct, stats.backspaces))
        } else if (stats.backspaces > 0) {
            parts.add("\u232b ${stats.backspaces}")
        }
        if (stats.forwardDeletes > 0) {
            parts.add("Del ${stats.forwardDeletes}")
        }
        val acSurv = stats.autoCorrectSurvivalPct
        if (acSurv != null && stats.autoCorrects > 0) {
            parts.add(String.format(Locale.US, "AC %.0f%% (%d)", acSurv, stats.autoCorrects))
        }
        if (stats.mergedTaps > 0) {
            parts.add("${stats.mergedTaps} merged")
        }
        if (stats.avgHoldMs != null) {
            parts.add("${stats.avgHoldMs}ms hold")
        }
        parts.add("${stats.sessions} sess")
        return "Stats: " + parts.joinToString(" \u00b7 ")
    }

    private fun formatUnits(u: Float): String {
        val rounded10 = (u * 10f).roundToInt()
        val rounded100 = (u * 100f).roundToInt()
        return if (rounded100 % 10 == 0) {
            String.format(Locale.US, "%.1f", rounded10 / 10f)
        } else {
            String.format(Locale.US, "%.2f", rounded100 / 100f)
        }
    }
}
