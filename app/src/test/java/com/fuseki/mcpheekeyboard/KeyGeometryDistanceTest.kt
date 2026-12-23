package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.hypot

/** [com.fuseki.mcpheekeyboard.swipe.KeyGeometry.distance] reads a table built from the key centers: it must match them on every design. */
class KeyGeometryDistanceTest {
    @Test
    fun letterDistancesAreTheKeyCenterDistances() {
        for (design in PrefsStore.QwertyDesign.entries) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            for (a in 'a'..'z') for (b in 'a'..'z') {
                val ia = a - 'a'
                val ib = b - 'a'
                val expected = if (geom.sameKey(a, b)) 0f else hypot(geom.keyX(ia) - geom.keyX(ib), geom.keyY(ia) - geom.keyY(ib))
                assertEquals("${design.id} $a$b", expected, geom.distance(a, b), 0f)
                assertEquals("${design.id} ${a.uppercaseChar()}$b", expected, geom.distance(a.uppercaseChar(), b), 0f)
            }
            assertEquals(4.0f, geom.distance('\'', 'a'), 0f)
            assertEquals(0f, geom.distance('\'', '\''), 0f)
        }
    }
}
