package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.image.ImageGenConfig
import com.fuseki.mcpheekeyboard.image.ImageProvider
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What is typed into the provider fields of Settings stays there until it is saved or discarded. */
class UnsavedProviderEntriesTest {

    private val stored = ImageGenConfig().withProviderSettings(
        provider = ImageProvider.OPENAI_GPT_IMAGE,
        model = "stored-model",
        endpointUrl = "https://images.example/v1",
        apiKey = "stored-key",
    )
    private val typed = ProviderEntries("https://other.example/v1", "typed-model", "typed-key")

    @Test
    fun typedEntriesComeBackAfterAnotherProviderWasShown() {
        val unsaved = UnsavedProviderEntries().typed(ImageProvider.OPENAI_GPT_IMAGE, typed, stored)

        assertEquals(ImageGenConfig().effectiveModel(ImageProvider.RECRAFT), unsaved.shown(ImageProvider.RECRAFT, stored).model)
        assertEquals(typed, unsaved.shown(ImageProvider.OPENAI_GPT_IMAGE, stored))
    }

    @Test
    fun entriesOfSeveralProvidersAreKeptAndSavedOneByOne() {
        val both = UnsavedProviderEntries()
            .typed(ImageProvider.OPENAI_GPT_IMAGE, typed, stored)
            .typed(ImageProvider.RECRAFT, typed.copy(apiKey = "second"), stored)
        val afterSaving = both.without(ImageProvider.OPENAI_GPT_IMAGE)

        assertEquals(setOf(ImageProvider.RECRAFT), afterSaving.byProvider.keys)
        assertEquals("stored-key", afterSaving.shown(ImageProvider.OPENAI_GPT_IMAGE, stored).apiKey)
        assertEquals("second", afterSaving.shown(ImageProvider.RECRAFT, stored).apiKey)
    }

    @Test
    fun entriesEqualToTheStoredOnesAreNotUnsaved() {
        val shown = UnsavedProviderEntries().shown(ImageProvider.OPENAI_GPT_IMAGE, stored)
        assertEquals(ProviderEntries("https://images.example/v1", "stored-model", "stored-key"), shown)

        val edited = UnsavedProviderEntries().typed(ImageProvider.OPENAI_GPT_IMAGE, shown.copy(apiKey = ""), stored)
        assertEquals("an emptied field is an entry too", "", edited.shown(ImageProvider.OPENAI_GPT_IMAGE, stored).apiKey)
        assertEquals(UnsavedProviderEntries(), edited.typed(ImageProvider.OPENAI_GPT_IMAGE, shown, stored))
    }

    @Test
    fun entriesSurviveTheSavedStateOfARotation() {
        val unsaved = UnsavedProviderEntries().typed(ImageProvider.BFL_FLUX, typed, stored)
        val restored = Json.decodeFromString<UnsavedProviderEntries>(Json.encodeToString(UnsavedProviderEntries.serializer(), unsaved))
        assertEquals(unsaved, restored)
    }

    @Test
    fun changedFieldsAreNamed() {
        assertEquals(emptyList<String>(), typed.changedFrom(typed))
        assertEquals(listOf("endpoint", "API key"), typed.changedFrom(ProviderEntries(model = "typed-model")))
    }

    private val settings by lazy {
        listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/fuseki/mcpheekeyboard/SettingsActivity.kt").readText()
    }

    private fun body(signature: String): String {
        val start = settings.indexOf(signature)
        check(start >= 0) { signature }
        return settings.substring(start, settings.indexOf("\n    }\n", start))
    }

    /** The screen cannot run here. Returning to it, choosing a card size and rotating all refill the fields. */
    @Test
    fun theFieldsAreFilledFromTypedEntriesFirst() {
        val fill = body("private fun populateImageGenFields(")
        assertTrue("unsavedImg.shown(provider, imgCfg)" in fill)
        assertFalse(Regex("""editImg\w+\.setText\(imgCfg""").containsMatchIn(fill))
        assertTrue(Regex("""doAfterTextChanged \{[^}]*noteTypedImgEntries\(\)""").containsMatchIn(settings))

        val state = body("override fun onSaveInstanceState(")
        for (part in listOf("unsavedImg", "selectedImgProvider", "filledAi", "filledVoice", "apiKeyBoundOrigin")) assertTrue(part, part in state)
        assertTrue("apiKeyBoundOrigin = " in body("override fun onRestoreInstanceState("))
    }

    @Test
    fun aPresetAndLeavingTheScreenAskBeforeTypedEntriesGo() {
        assertTrue("askAboutUnsaved(" in body("private fun applyAiPreset("))
        assertTrue("askAboutUnsaved(" in body("private val unsavedGuard = "))
        val permission = body("override fun onRequestPermissionsResult(")
        // The question before Back waits for the keyboard to close, so what is unsaved is asked itself.
        assertTrue(Regex("""if \(.*unsavedEntries\(\)\.isEmpty\(\)\) \{\s+finish\(\)""").containsMatchIn(permission))
        // A screen that Android ended behind the permission question gets the answer before onResume.
        assertTrue("updateUnsavedGuard()" in body("override fun onRestoreInstanceState("))
    }

    @Test
    fun voicePermissionTextsStateFactsInsteadOfGivingInstructions() {
        val texts = listOf("private fun maybeRequestMicPermissionFromIntent(", "override fun onRequestPermissionsResult(")
            .flatMap { Regex(""""([^"]{12,})"""").findAll(body(it).substringBefore("REQ_READ_CONTACTS")).map { m -> m.groupValues[1] } }
        assertEquals("$texts", 3, texts.size)
        for (text in texts) {
            assertFalse(text, Regex("""(?i)\b(tap|check|enable|open|try|press|allow|use)\b""").containsMatchIn(text))
        }
    }
}
