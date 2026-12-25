package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.TelemetrySchema
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `eval/telemetry-schema/v<n>.json` holds the statements the phone runs, for the tests that run them
 * in real SQLite (`scripts/test_telemetry_schema.py`). Files of earlier versions are never rewritten:
 * they are the databases in use that an upgrade starts from.
 *
 * Writing the file of a new version:
 *   MCPHEE_UPDATE_SCHEMA=true ./gradlew :app:testDebugUnitTest --tests "*TelemetrySchemaParityTest*"
 */
class TelemetrySchemaParityTest {

    private val dir = listOf(File("../eval"), File("eval")).first { it.isDirectory }.resolve("telemetry-schema")

    private val json = Json { prettyPrint = true }

    private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))

    private fun exported(): JsonElement = JsonObject(
        mapOf(
            "version" to JsonPrimitive(TelemetrySchema.VERSION),
            "create" to strings(TelemetrySchema.create),
            "steps" to JsonArray(
                TelemetrySchema.steps.map { step ->
                    JsonObject(
                        mapOf(
                            "version" to JsonPrimitive(step.version),
                            "columns" to JsonArray(step.columns.map { strings(listOf(it.table, it.definition)) }),
                            "statements" to strings(step.statements),
                        ),
                    )
                },
            ),
        ),
    )

    @Test
    fun theCheckedInStatementsAreTheOnesThePhoneRuns() {
        val file = dir.resolve("v${TelemetrySchema.VERSION}.json")
        val expected = json.encodeToString(JsonElement.serializer(), exported()) + "\n"
        if (System.getenv("MCPHEE_UPDATE_SCHEMA") == "true") {
            file.parentFile!!.mkdirs()
            file.writeText(expected)
        }
        assertTrue("$file is missing", file.isFile)
        assertEquals("the schema changed without a new version", expected, file.readText())
    }

    /** The store itself does not run here. */
    @Test
    fun everyColumnOfAKeyOrCorrectionIsWritten() {
        val store = ServiceSource.main.resolve("telemetry/TelemetryStore.kt").readText()
        for ((table, insert) in listOf("key_events" to "insertKeyEvent", "correction_events" to "insertCorrectionEvent")) {
            val sql = TelemetrySchema.create.single { it.startsWith("CREATE TABLE $table (") }
            val columns = sql.lines().drop(1).dropLast(1).map { it.trim().substringBefore(' ') }
            val written = Regex("""put\("(\w+)"""").findAll(store.substringAfter("fun $insert(").substringBefore(".insertOrThrow("))
            // What a tap was meant for is not known before its word has ended.
            assertEquals(columns - setOf("id", "meant_letter"), written.map { it.groupValues[1] }.toList())
        }
    }

    @Test
    fun everyVersionHasItsStepInOrder() {
        assertEquals((2..TelemetrySchema.VERSION).toList(), TelemetrySchema.steps.map { it.version })
    }
}
