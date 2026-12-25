package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.LearningQueries
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What the personal model is taught. `eval/telemetry-schema/learning-queries.json` holds the SQL for
 * the tests that run it in real SQLite (`scripts/test_learning_queries.py`). Writing it:
 *   MCPHEE_UPDATE_SCHEMA=true ./gradlew :app:testDebugUnitTest --tests "*LearningQueriesTest*"
 */
class LearningQueriesTest {

    private val json = Json { prettyPrint = true }

    /** The store itself needs a phone. WrittenWordsTest: what the model makes of a row. */
    @Test
    fun theStoreHandsEveryWrittenTextToTheModel() {
        val building = ServiceSource.main.resolve("telemetry/TelemetryStore.kt").readText()
            .substringAfter("fun computePersonalTypingModel(").substringBefore("return builder.build()")
        assertTrue(
            """
            |        db.rawQuery(learning.writtenTexts, null).use { cursor ->
            |            while (cursor.moveToNext()) builder.addWrittenText { cursor.getString(cursor.getColumnIndexOrThrow(it)) }
            |        }
            """.trimMargin() in building,
        )
    }

    @Test
    fun theCheckedInQueriesAreTheOnesThePhoneRuns() {
        val queries = LearningQueries(ownPackage = "com.fuseki.mcpheekeyboard")
        val file = listOf(File("../eval"), File("eval")).first { it.isDirectory }
            .resolve("telemetry-schema/learning-queries.json")
        val exported = JsonObject(
            mapOf(
                "organic_session" to JsonPrimitive(queries.organicSession("s")),
                "field_texts" to JsonPrimitive(queries.fieldTexts),
                "written_texts" to JsonPrimitive(queries.writtenTexts),
                "corrections" to JsonPrimitive(queries.corrections),
                "letter_presses" to JsonPrimitive(queries.letterPresses(geometries = 1)),
                "space_presses" to JsonPrimitive(queries.spacePresses(geometries = 1)),
            ),
        )
        val expected = json.encodeToString(JsonElement.serializer(), exported) + "\n"
        if (System.getenv("MCPHEE_UPDATE_SCHEMA") == "true") file.writeText(expected)
        assertTrue("$file is missing", file.isFile)
        assertEquals(expected, file.readText())
    }
}
