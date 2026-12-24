package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/** A rewrite worked out in the background belongs to the field it was read from. */
class RewriteAfterLeavingWiringTest {
    @Test
    fun aRewriteIsDroppedWhenTheFieldWasLeft() {
        val inBackground = ServiceSource.functions.mapValues { (_, body) -> body.substringAfter("serviceScope.launch {", "") }
            .filterValues { "applyFullRewrite(" in it }
        assertEquals(setOf("onFixAll", "onConvertCaps"), inBackground.keys)
        val unchecked = inBackground.filterValues { "if (currentInputConnection !== ic) return@launch" !in it.substringBefore("applyFullRewrite(") }
        assertEquals(emptySet<String>(), unchecked.keys)
    }
}
