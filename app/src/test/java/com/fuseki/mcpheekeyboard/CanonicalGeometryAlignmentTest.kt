package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.CanonicalKeyMapper
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyHitBox
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * A press on the middle of a painted letter key must reach the decoders, telemetry and touch
 * calibration as that key's canonical center, on every design. Keys are laid out here the way
 * `KeyboardView` lays them out.
 */
class CanonicalGeometryAlignmentTest {

    private val widthPx = 1080f
    private val keyHeightPx = 150f
    private val marginVPx = 10f
    private val marginHPx = 8f
    private val bottomExtraPx = 20f

    private fun paint(design: PrefsStore.QwertyDesign, rows: List<List<KeyDef>>): List<List<KeyHitBox>> {
        var y = marginVPx * 0.72f
        return rows.mapIndexed { i, row ->
            val isLast = i == rows.lastIndex
            val h = keyHeightPx * KeyboardLayout.rowHeightScale(design, row, isLast) + if (isLast) bottomExtraPx else 0f
            val boxes = KeyboardHitTester.computeRowKeyRects(
                widths = FloatArray(row.size) { row[it].width },
                isSpacers = BooleanArray(row.size) { row[it].isSpacer },
                totalWidth = widthPx,
                rowTop = y,
                rowHeight = h,
                gapPx = marginHPx,
            )
            y += h + marginVPx
            boxes
        }
    }

    private fun mapperFor(design: PrefsStore.QwertyDesign, rows: List<List<KeyDef>>, boxes: List<List<KeyHitBox>>) =
        CanonicalKeyMapper.build(design, rows, boxes, widthPx, marginVPx) ?: error("${design.id} has no canonical mapping")

    @Test
    fun paintedLetterCentersLandOnTheirCanonicalCentersOnEveryDesign() {
        val failures = ArrayList<String>()
        for (design in PrefsStore.QwertyDesign.entries) {
            for (numberRow in listOf(false, true)) {
                val rows = KeyboardLayout.QWERTY.getRows(numberRow, design)
                val boxes = paint(design, rows)
                val mapper = mapperFor(design, rows, boxes)
                val geom = KeyboardLayout.computeKeyGeometry(design)
                // A key at the screen edge is painted a quarter gap inside its touch interval; nothing else may differ.
                val edgeShift = marginHPx / 4f / mapper.unitW
                for ((r, row) in rows.withIndex()) {
                    for ((c, key) in row.withIndex()) {
                        val box = boxes[r][c]
                        val p = mapper.toCanonical((box.left + box.right) / 2f, (box.top + box.bottom) / 2f)
                        for (ch in key.representedLetters()) {
                            val i = ch - 'a'
                            val dx = p.x - geom.keyX(i)
                            val dy = p.y - geom.keyY(i)
                            if (abs(dx) > edgeShift + 1e-4f || abs(dy) > 1e-3f) {
                                failures.add("${design.id} numberRow=$numberRow `$ch` off by (%.3f, %.3f)".format(dx, dy))
                            }
                        }
                    }
                }
            }
        }
        assertTrue("Painted letters off their canonical centers:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun spacePressesAndSpaceSpansShareOneX() {
        for (design in PrefsStore.QwertyDesign.entries) {
            val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
            val boxes = paint(design, rows)
            val mapper = mapperFor(design, rows, boxes)
            val geom = KeyboardLayout.computeKeyGeometry(design)
            // Touch intervals of the Space keys: where a press counts as Space.
            val spaceSpans = rows.flatMap { row ->
                val total = row.sumOf { it.width.toDouble() }.toFloat()
                var left = 0f
                row.mapNotNull { key ->
                    val span = (left / total * widthPx) to ((left + key.width) / total * widthPx)
                    left += key.width
                    span.takeIf { key.code == KeyCode.SPACE }
                }
            }
            for (ch in geom.spaceNeighbors) {
                val i = ch - 'a'
                val lo = geom.spaceBelowX[2 * i]
                val hi = geom.spaceBelowX[2 * i + 1]
                val match = spaceSpans.any { (l, r) ->
                    abs(mapper.toCanonical(l, 0f).x - lo) < 1e-3f && abs(mapper.toCanonical(r, 0f).x - hi) < 1e-3f
                }
                assertTrue("${design.id} `$ch` Space span ($lo, $hi) is not where a Space press maps", match)
            }
        }
    }

    @Test
    fun a1A2AndClassicTakeTheirCentersFromTheirOwnUnevenRows() {
        for (design in listOf(
            PrefsStore.QwertyDesign.QWERTY_CLASSIC,
            PrefsStore.QwertyDesign.QWERTY_INVERTED,
            PrefsStore.QwertyDesign.QWERTY_NAV,
        )) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            // Their bottom-row letter keys differ in width, so the gaps between neighbouring centers differ.
            val pitches = "zxcvbnm".zipWithNext { a, b -> geom.keyX(b - 'a') - geom.keyX(a - 'a') }
            assertTrue("${design.id} pitches $pitches", pitches.max() - pitches.min() > 0.05f)
        }
    }

    @Test
    fun geometryIdNamesOneGeometryRevisionIndependentOfDesignId() {
        val ids = PrefsStore.QwertyDesign.entries.associateWith { KeyboardLayout.geometryId(it) }
        assertEquals("every design has its own geometry id", ids.size, ids.values.toSet().size)
        for ((design, id) in ids) {
            assertTrue("geometryId must use geometry-only g1 prefix: $id", id.startsWith("g1:"))
            assertEquals(19, id.length)
            assertEquals(id, KeyboardLayout.geometryId(design))
        }

        val design = PrefsStore.QwertyDesign.QWERTY_INVERTED
        val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
        val scales = rows.mapIndexed { i, row -> KeyboardLayout.rowHeightScale(design, row, i == rows.lastIndex) }
        val geom = KeyboardLayout.computeKeyGeometry(design)
        fun idOf(r: List<List<KeyDef>> = rows, s: List<Float> = scales, g: KeyGeometry = geom) =
            KeyboardLayout.geometryIdOf(r, s, g)
        assertEquals(ids.getValue(design), idOf())

        // A key 0.05u wider is a new revision.
        val wider = rows.map { row -> row.map { if (it.label == "n") it.copy(width = it.width + 0.05f) else it } }
        assertNotEquals(idOf(), idOf(r = wider))
        // So are a taller row and different canonical positions.
        assertNotEquals(idOf(), idOf(s = scales.mapIndexed { i, v -> if (i == 0) v * 1.1f else v }))
        assertNotEquals(idOf(), idOf(g = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)))
        assertEquals(SwipeGeometry.DEFAULT_GEOMETRY, KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC))
    }
}
