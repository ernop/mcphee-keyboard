package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.PrefsStore.QwertyDesign
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Practice (Trainer, playground) and old layout ids: what calibration and learning may count. */
class PracticeIsolationTest {

    @Test
    fun pressesRecordedByBuild134OnAnUnchangedLayoutBelongToItsCurrentRevision() {
        // Ids exactly as build 134 (801c292) exported them in eval/layout-geometry.json.
        val build134 = mapOf(
            QwertyDesign.COMPACT_16_ASTRA to "c16_astra_c:a110c7549e0704fe",
            QwertyDesign.QWERTY_NAV to "a2_nav_strip:8a7237eedd600c32",
            QwertyDesign.ERGO_PERSONAL to "r5_ernest_split:ea677afbcde6e976",
        )
        for ((design, oldId) in build134) {
            val ids = KeyboardLayout.recordedGeometryIds(design)
            assertEquals(KeyboardLayout.geometryId(design), ids.first())
            assertTrue("$oldId is ${design.id}'s geometry", oldId in ids)
            assertEquals(1 + PrefsStore.LayoutLineage.allEntries().size, ids.toSet().size)
        }
        // Another layout's old id names another geometry.
        assertFalse("c16_astra_c:a110c7549e0704fe" in KeyboardLayout.recordedGeometryIds(QwertyDesign.QWERTY_NAV))
        assertFalse("a2_nav_strip:0000000000000000" in KeyboardLayout.recordedGeometryIds(QwertyDesign.QWERTY_NAV))
    }

    @Test
    fun everyTelemetryQueryJudgesOrganicSessionsByTheOneCondition() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val telemetry = File(src, "com/fuseki/mcpheekeyboard/telemetry").listFiles()!!.associate { it.name to it.readText() }
        // The only session_origin test is inside organicSession, which also checks the package and the field's class.
        val tests = telemetry.filterValues { Regex("""COALESCE\([^)]*session_origin""").containsMatchIn(it) }
        assertEquals(setOf("LearningQueries.kt"), tests.keys)
        assertEquals(1, Regex("""COALESCE\([^)]*session_origin""").findAll(tests.values.single()).count())
        fun uses(file: String) = Regex("""\borganicSession\((?!alias)""").findAll(telemetry.getValue(file)).count()
        assertEquals("layout statistics, calibration, keys and corrections that wrote words", 5, uses("TelemetryStore.kt"))
        assertEquals("drafts, final texts, corrections", 3, uses("LearningQueries.kt"))
    }

    @Test
    fun everyPersonalKnowledgeWriteInTheServiceIsRefusedDuringDrillsAndWhereContentIsWithheld() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val text = File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val write = Regex(
            """\b(it|pk|engine|store|personalKnowledgeStore\??)\.(addCustomWords?|removeCustomWord|ignoreWord|unignoreWord|unignoreAll|markNotRare|unmarkNotRare|upsertPreferredForm|removePreferredForm)\(""",
        )
        val starts = Regex("""(?m)^    (?:override |private |internal )*fun """).findAll(text).map { it.range.first }.toList() + text.length
        val writers = starts.zipWithNext().map { (a, b) -> text.substring(a, b) }.filter { write.containsMatchIn(it) }
        assertEquals(11, writers.size)
        for (body in writers) {
            val name = body.substringAfter("fun ").substringBefore("(")
            assertTrue("$name changes personal knowledge without the guard", "refusePersonalEdit(" in body)
        }
        val guard = text.substringAfter("private fun refusePersonalEdit(").substringBefore("\n    }\n")
        assertTrue("activeTrainerSpec != null" in guard && "contentWithheldWhere()" in guard)
        // Drills do not let personal shorthands rewrite their words.
        assertEquals(2, Regex("""needsBoundaryAutoCorrectCheck\([^)]*autoShorthand = activeTrainerSpec == null\)""").findAll(text).count())
        assertEquals(2, Regex("""autoShorthand = activeTrainerSpec == null,""").findAll(text).count())
        // Nor do their chips, whose text (some of it private) the drill's result would store.
        val strip = text.substringAfter("private fun renderStrip() {").substringBefore("\n    }\n")
        for (chips in listOf("matchingPhrases", "matchingSnippets")) {
            assertTrue(chips, "$chips = if (activeTrainerSpec == null) $chips else emptyList()" in strip)
        }
    }
}
