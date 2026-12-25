package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    /** It names words of the field and replaces them there. */
    @Test
    fun aReportOnTheOriginOfItsWordsIsDroppedToo() {
        val body = ServiceSource.function("onRequestOrigins").substringAfter("serviceScope.launch {")
        val report = body.substringAfter("engine.originReport(")
        assertEquals("nothing is shown before", "\n                val report = ", body.substringBefore("engine.originReport(").substringAfter("try {"))
        assertTrue("if (currentInputConnection !== ic) return@launch" in report.substringBefore("latestOriginReport = report"))
    }
}
