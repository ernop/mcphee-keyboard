package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.image.ImageProvider
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.llm.LlmConfigStore
import com.fuseki.mcpheekeyboard.llm.VoiceApiKeySource
import com.fuseki.mcpheekeyboard.llm.VoiceTranscribeConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A settings file that cannot be read keeps the owner's keys until he replaces it himself. */
class LlmConfigStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var store: LlmConfigStore

    @Before
    fun setUp() {
        file = File(folder.root, "settings.json")
        store = LlmConfigStore(file)
    }

    private val readable = """{"endpointUrl":"https://ai.example/v1","model":"m","apiKey":"$KEY"}"""

    /** Damage of different kinds, each around the same stored key. */
    private val damaged = mapOf(
        "unknown wire format" to """{"apiKey":"$KEY","wireFormat":"SOMETHING_NEWER"}""",
        "unknown image provider" to """{"apiKey":"$KEY","imageGen":{"activeProvider":"SOMETHING_NEWER"}}""",
        "wrong type" to """{"apiKey":"$KEY","apiKeysByOrigin":["$KEY"]}""",
        "cut off" to """{"apiKey":"$KEY","endpointUrl":"https://ai.exam""",
        "key in the wrong place" to """{"apiKeysByOrigin":{"$KEY":[1]}}""",
        "empty file" to "",
    )

    @Test
    fun settingsThatCannotBeReadStayOnDiskWhateverIsSaved() {
        for ((kind, content) in damaged) {
            file.writeText(content)
            val loaded = store.load()
            assertNotNull(kind, loaded.unreadable)

            // What the keyboard does on a tap on a card size, and Settings on Save.
            val changed = loaded.copy(imageGen = loaded.effectiveImageGen().copy(activeProvider = ImageProvider.RECRAFT))
            assertFalse(kind, store.save(changed))
            assertFalse(kind, store.save(LlmConfig(endpointUrl = "https://new.example/v1", model = "n")))
            assertEquals(kind, content, file.readText())
        }
    }

    @Test
    fun settingsDamagedAfterTheyWereReadAreNotOverwrittenEither() {
        file.writeText(readable)
        val loaded = store.load()
        assertNull(loaded.unreadable)

        val content = damaged.getValue("cut off")
        file.writeText(content)
        assertFalse(store.save(loaded.copy(model = "other")))
        assertEquals(content, file.readText())
    }

    @Test
    fun theEmptyConfigOfAnUnreadableFileIsNotSavedOverRepairedSettings() {
        file.writeText(damaged.getValue("unknown wire format"))
        val loaded = store.load()

        file.writeText(readable)
        assertFalse(store.save(loaded.copy(model = "other")))
        assertEquals(readable, file.readText())
    }

    @Test
    fun theReportNamesThePlaceAndNeverQuotesTheFile() {
        for ((kind, content) in damaged) {
            file.writeText(content)
            val report = store.load().unreadable.orEmpty()
            assertFalse("$kind: $report", KEY in report)
            assertTrue("$kind: $report", report.startsWith("settings.json cannot be read"))
        }
        file.writeText(damaged.getValue("unknown image provider"))
        assertTrue(" at imageGen.activeProvider. " in store.load().unreadable.orEmpty())
    }

    @Test
    fun replacingKeepsTheUnreadableFileUnderAnotherName() {
        val content = damaged.getValue("unknown wire format").toByteArray()
        file.writeBytes(content)
        val entered = store.load().copy(endpointUrl = "https://new.example/v1", model = "n")

        val kept = store.replaceUnreadable(entered)

        assertArrayEquals(content, kept.readBytes())
        val stored = store.load()
        assertNull(stored.unreadable)
        assertEquals("https://new.example/v1", stored.endpointUrl)
        assertEquals(setOf("settings.json", kept.name), folder.root.list().orEmpty().toSet())
        assertTrue("later changes are saved again", store.save(stored.copy(model = "o")))
        assertEquals("o", store.load().model)
    }

    @Test
    fun readableAndMissingSettingsAreSavedAsBefore() {
        val none = store.load()
        assertNull(none.unreadable)
        assertTrue(store.save(none.copy(endpointUrl = "https://ai.example/v1", model = "m", apiKey = KEY)))

        val stored = store.load()
        assertEquals(KEY, stored.effectiveApiKeyForCurrentOrigin())
        assertEquals("https://ai.example:443", stored.apiKeyOrigin)
        assertEquals(listOf("settings.json"), folder.root.list().orEmpty().toList())
    }

    /** The screens cannot run here. A refused save must reach the owner, and so must the damage itself. */
    @Test
    fun everyScreenTellsWhenSettingsWereNotSavedOrNotRead() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/fuseki/mcpheekeyboard")
        for (screen in listOf("SettingsActivity.kt", "image/HandwritingOutputActivity.kt")) {
            val saves = Regex("""(?m)^.*onfigStore\.save\(.*$""").findAll(src.resolve(screen).readText()).map { it.value.trim() }.toList()
            assertEquals("$screen: $saves", 1, saves.size)
            assertTrue("$screen: $saves", saves.single().startsWith("if ("))
        }
        val panel = src.resolve("ui/McpheePanelView.kt").readText()
        for (tab in listOf("renderAiTab", "renderPngTab")) {
            val body = panel.substringAfter("private fun $tab()").substringBefore("\n    }\n")
            assertTrue(tab, "config.unreadable" in body)
        }
        val service = src.resolve("KeyboardService.kt").readText()
        for ((callback, reason) in listOf("onRequestWordChooser" to "aiDisabledReason", "onRequestContextualSynonyms" to "aiError")) {
            val body = service.substringAfter("override fun $callback()").substringBefore("\n    }\n")
            assertTrue(callback, Regex("$reason = \\w+\\.unreadable\\b").containsMatchIn(body))
        }
    }

    /** Saving fields filled before a repair from the computer would undo it, keys included. */
    @Test
    fun settingsRepairedMeanwhileReplaceTheFieldsNobodyTypedIn() {
        val resume = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/fuseki/mcpheekeyboard/SettingsActivity.kt").readText()
            .substringAfter("override fun onResume()").substringBefore("\n    }\n")
        assertTrue("if (aiFieldEntries() == filledAi) populateAiFields(currentLlmConfig)" in resume)
        assertTrue("else renderAiStatus(currentLlmConfig)" in resume)
    }

    @Test
    fun voiceTranscribeConfigPersistsAndReusesSavedGeminiKeyWhenDedicatedKeyIsBlank() {
        val empty = LlmConfig()
        assertEquals("" to VoiceApiKeySource.NONE, empty.effectiveVoiceApiKeyWithSource())
        assertEquals(VoiceTranscribeConfig.DEFAULT_MODEL, empty.effectiveVoiceTranscribe().effectiveModel())

        val fromImage = empty.copy(
            imageGen = empty.effectiveImageGen().withProviderSettings(
                provider = ImageProvider.GOOGLE_GEMINI,
                model = ImageProvider.GOOGLE_GEMINI.defaultModel,
                endpointUrl = ImageProvider.GOOGLE_GEMINI.defaultEndpointUrl,
                apiKey = "img-gemini-key",
            ),
        )
        assertEquals("img-gemini-key" to VoiceApiKeySource.IMAGE_GEMINI, fromImage.effectiveVoiceApiKeyWithSource())

        val proxy = fromImage.copy(imageGen = fromImage.effectiveImageGen().withProviderSettings(
            provider = ImageProvider.GOOGLE_GEMINI, model = "proxy",
            endpointUrl = "https://proxy.example/v1beta", apiKey = "fake-proxy-key",
        ))
        assertEquals("" to VoiceApiKeySource.NONE, proxy.effectiveVoiceApiKeyWithSource())

        val fromAi = fromImage.copy(endpointUrl = LlmConfig.PRESET_GEMINI_URL, model = LlmConfig.PRESET_GEMINI_MODEL)
            .withApiKeyForCurrentOrigin("ai-gemini-key")
        assertEquals("ai-gemini-key" to VoiceApiKeySource.AI_GEMINI, fromAi.effectiveVoiceApiKeyWithSource())

        val dedicated = fromAi.copy(voiceTranscribe = VoiceTranscribeConfig(apiKey = "voice-gemini-key", model = "gemini-transcribe-live-1"))
        assertEquals("voice-gemini-key" to VoiceApiKeySource.VOICE, dedicated.effectiveVoiceApiKeyWithSource())

        assertTrue(store.save(dedicated))
        val reloaded = store.load()
        assertEquals("voice-gemini-key", reloaded.effectiveVoiceApiKey())
        assertEquals("gemini-transcribe-live-1", reloaded.effectiveVoiceTranscribe().effectiveModel())
    }

    private companion object {
        const val KEY = "sk-not-a-real-key-1234"
    }
}
