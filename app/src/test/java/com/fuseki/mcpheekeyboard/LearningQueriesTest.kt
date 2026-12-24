package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.TextSource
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

    private val queries = LearningQueries(ownPackage = "com.fuseki.mcpheekeyboard")

    @Test
    fun theCheckedInQueriesAreTheOnesThePhoneRuns() {
        val file = listOf(File("../eval"), File("eval")).first { it.isDirectory }
            .resolve("telemetry-schema/learning-queries.json")
        val exported = JsonObject(
            mapOf(
                "organic_session" to JsonPrimitive(queries.organicSession("s")),
                "entered_texts" to JsonPrimitive(queries.enteredTexts),
                "corrections" to JsonPrimitive(queries.corrections),
            ),
        )
        val expected = Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), exported) + "\n"
        if (System.getenv("MCPHEE_UPDATE_SCHEMA") == "true") file.writeText(expected)
        assertTrue("$file is missing", file.isFile)
        assertEquals(expected, file.readText())
    }

    private val known = setOf("see", "you", "soon", "there")

    private fun taught(vararg texts: Pair<TextSource?, String>): PersonalTypingModel =
        PersonalTypingModel.Builder(isVerifiedWord = { it in known }).apply {
            for ((source, text) in texts) {
                LearningQueries.learn(this, 7L, source, text, messageId = null, PersonalTypingModel.FieldCaps.SENTENCES)
            }
        }.build()

    @Test
    fun wordsOfSeparatePiecesAreCountedButNotAsNeighbours() {
        val model = taught(null to "see you\nsoon there")
        assertEquals(4, model.totalTokens)
        assertEquals("one session", 1, model.sessionCount)
        assertTrue(model.bigramBoostBits("see", "you") > 0f)
        assertTrue(model.bigramBoostBits("soon", "there") > 0f)
        assertEquals("a line apart", 0f, model.bigramBoostBits("you", "soon"), 0f)
    }

    @Test
    fun theSameWordsEnteredTwiceInASessionCountTwice() {
        assertEquals(6, taught(null to "see you soon\nsee you soon").totalTokens)
    }

    @Test
    fun aRowFromBeforeV9CountsItsFinalTextOnlyWhereNoDraftHasIt() {
        for (draft in listOf(TextSource.DRAFT_COMMIT, TextSource.LEGACY_SESSION_CLOSE_DRAFT)) {
            assertEquals(3, taught(draft to "see you soon", TextSource.SESSION_FINAL_TEXT to "see you soon").totalTokens)
            assertEquals(5, taught(draft to "see you soon", TextSource.SESSION_FINAL_TEXT to "you there").totalTokens)
        }
    }
}
