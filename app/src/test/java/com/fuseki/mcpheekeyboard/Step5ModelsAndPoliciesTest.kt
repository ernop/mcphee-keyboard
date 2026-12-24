package com.fuseki.mcpheekeyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import com.fuseki.mcpheekeyboard.clipboard.ClipKind
import com.fuseki.mcpheekeyboard.llm.LlmClient
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.llm.LlmResult
import com.fuseki.mcpheekeyboard.llm.LlmWireFormat
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Step5ModelsAndPoliciesTest {

    @Test
    fun llmConfigIsolatesPerOriginKeysAndSpeaksExplicitWireFormats() {
        val openaiCfg = LlmConfig(
            endpointUrl = LlmConfig.PRESET_OPENAI_URL,
            model = LlmConfig.PRESET_OPENAI_MODEL,
        ).withApiKeyForCurrentOrigin("sk-openai-test")

        assertEquals("sk-openai-test", openaiCfg.effectiveApiKeyForCurrentOrigin())

        // Switching to Gemini preserves OpenAI key in map without leaking it to Gemini.
        val geminiCfg = openaiCfg.copy(
            endpointUrl = LlmConfig.PRESET_GEMINI_URL,
            model = LlmConfig.PRESET_GEMINI_MODEL,
            apiKey = "",
            apiKeyOrigin = "",
        )
        assertEquals("", geminiCfg.effectiveApiKeyForCurrentOrigin())
        val geminiWithKey = geminiCfg.withApiKeyForCurrentOrigin("gm-gemini-test")
        assertEquals("gm-gemini-test", geminiWithKey.effectiveApiKeyForCurrentOrigin())

        // Switching back to OpenAI resolves OpenAI's own key cleanly.
        val backToOpenAi = geminiWithKey.copy(
            endpointUrl = LlmConfig.PRESET_OPENAI_URL,
            apiKey = "",
            apiKeyOrigin = "",
        )
        assertEquals("sk-openai-test", backToOpenAi.effectiveApiKeyForCurrentOrigin())

        // Explicit wire formats never cross-sniff incompatible response schemas.
        val ollamaGenBody = """{"response":"Tightened output."}"""
        val wrongDialect = LlmClient.parseChatCompletionResponse(
            200,
            ollamaGenBody,
            "qwen2.5:14b",
            45L,
            LlmWireFormat.OPENAI_CHAT,
        )
        assertTrue(wrongDialect is LlmResult.Error)
        assertEquals("LLM_EMPTY_OUTPUT", (wrongDialect as LlmResult.Error).code)

        val rightDialect = LlmClient.parseChatCompletionResponse(
            200,
            ollamaGenBody,
            "qwen2.5:14b",
            45L,
            LlmWireFormat.OLLAMA_GENERATE,
        )
        assertTrue(rightDialect is LlmResult.Success)
        assertEquals("Tightened output.", (rightDialect as LlmResult.Success).outputText)

        val genPayload = LlmClient.buildRequestPayload("qwen2.5:14b", "Hello", LlmWireFormat.OLLAMA_GENERATE)
        assertTrue(genPayload.contains("\"prompt\":\"Hello\""))
        assertTrue(genPayload.contains("\"stream\":false"))
    }

    @Test
    fun clipItemFormatsImageLabelsFromDimensionsWithoutFabricatingContentText() {
        val img = ClipItem(
            id = 7L,
            content = "",
            category = ClipItem.CATEGORY_IMAGE,
            imagePath = "/data/user/0/pkg/files/clipboard_images/abc.png",
            mimeType = "image/png",
            kind = ClipKind.IMAGE,
            imageWidth = 1080,
            imageHeight = 1920,
        )
        assertTrue(img.isImage)
        assertEquals("", img.content)
        assertEquals("Image \u00b7 1080\u00d71920 PNG", img.preview())
        assertEquals("Image \u00b7 1080\u00d71920 PNG", img.metadataSummary())

        val textClip = ClipItem(id = 8L, content = "Plain note")
        assertFalse(textClip.isImage)
        assertEquals(ClipKind.TEXT, textClip.kind)
        assertEquals("Plain note", textClip.preview())
    }

    @Test
    fun fieldPolicyDefaultAllowsSafeFeaturesAndSensitiveFlagTracksPrivacy() {
        val def = FieldPolicy.DEFAULT
        assertFalse(def.isSensitiveField)
        assertTrue(def.allowPrivateSnippets)
        assertNull(def.contentWithheld)
        assertTrue(def.copy(isIncognitoField = true).isSensitiveField)
    }

    /** There a capital says nothing about a word. The same bits mean something else in a field that is not for text. */
    @Test
    fun aFieldSaysWhetherItBeginsEveryWordWithACapital() {
        fun capitalizes(inputType: Int) = FieldPolicy.fromEditorInfo(EditorInfo().apply { this.inputType = inputType }).capitalizesWords
        for (flag in listOf(InputType.TYPE_TEXT_FLAG_CAP_WORDS, InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)) {
            assertTrue(capitalizes(InputType.TYPE_CLASS_TEXT or flag))
            assertFalse(capitalizes(InputType.TYPE_CLASS_PHONE or flag))
        }
        assertFalse(capitalizes(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
    }

    @Test
    fun fieldPolicyIgnoresAppNoSuggestionsByDefaultAndStillProtectsPasswordsAndNumericFields() {
        fun info(inputType: Int, imeOptions: Int = 0) = EditorInfo().apply {
            this.inputType = inputType
            this.imeOptions = imeOptions
        }

        // Google Search (TYPE_TEXT_FLAG_NO_SUGGESTIONS) and Gemini (NO_SUGGESTIONS | AUTO_CORRECT):
        // default honorAppNoSuggestions=false keeps suggestions, auto-correct, and analysis active.
        val googleSearch = FieldPolicy.fromEditorInfo(
            info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
        )
        assertTrue(googleSearch.appRequestedNoSuggestions)
        assertTrue(googleSearch.allowSuggestions)
        assertTrue(googleSearch.allowAutoCorrect)
        assertTrue(googleSearch.allowAutoCap)
        assertTrue(googleSearch.allowAnalysis)
        assertTrue(googleSearch.allowComposing)
        assertNull(googleSearch.disabledReason)

        // A TYPE_NULL editor (a terminal) takes key events and committed text, never a composing span.
        val raw = FieldPolicy.fromEditorInfo(info(InputType.TYPE_NULL))
        assertFalse(raw.allowComposing)
        assertTrue(raw.allowSuggestions)
        assertFalse(FieldPolicy.fromEditorInfo(info(InputType.TYPE_CLASS_NUMBER)).allowComposing)
        assertFalse(FieldPolicy.fromEditorInfo(null).allowComposing)

        val geminiPrompt = FieldPolicy.fromEditorInfo(
            info(
                InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                    InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            ),
        )
        assertTrue(geminiPrompt.allowSuggestions)
        assertTrue(geminiPrompt.allowAutoCorrect)
        assertNull(geminiPrompt.disabledReason)

        // Firefox URL bar / email fields stay active by default.
        val uriField = FieldPolicy.fromEditorInfo(
            info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI),
        )
        assertTrue(uriField.isUriOrEmailField)
        assertTrue(uriField.allowSuggestions)
        assertTrue(uriField.allowAutoCorrect)
        assertNull(uriField.disabledReason)

        // Opt-in honorAppNoSuggestions=true respects both NO_SUGGESTIONS and URI/email fields.
        val honoredSearch = FieldPolicy.fromEditorInfo(
            info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
            honorAppNoSuggestions = true,
        )
        assertFalse(honoredSearch.allowSuggestions)
        assertFalse(honoredSearch.allowAutoCorrect)
        assertEquals("No-suggestions field", honoredSearch.disabledReason)

        val honoredUri = FieldPolicy.fromEditorInfo(
            info(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI),
            honorAppNoSuggestions = true,
        )
        assertFalse(honoredUri.allowAutoCorrect)
        assertEquals("URL / email field", honoredUri.disabledReason)

        // Password fields stay strictly gated regardless of honorAppNoSuggestions.
        for (pwType in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )) {
            val pw = FieldPolicy.fromEditorInfo(info(pwType), honorAppNoSuggestions = false)
            assertTrue("Expected password flag for 0x${pwType.toString(16)}", pw.isPasswordField)
            assertTrue(pw.isSensitiveField)
            assertFalse(pw.allowSuggestions)
            assertFalse(pw.allowAutoCorrect)
            assertFalse(pw.allowAnalysis)
            assertFalse(pw.allowPrivateSnippets)
            assertNotNull(pw.disabledReason)
        }

        // Numeric fields stay gated.
        val num = FieldPolicy.fromEditorInfo(info(InputType.TYPE_CLASS_NUMBER), honorAppNoSuggestions = false)
        assertTrue(num.isNumericOrCodeField)
        assertFalse(num.allowAutoCorrect)
        assertEquals("Numeric field", num.disabledReason)

        // Incognito fields keep privacy guards ON while still allowing suggestions and auto-correct.
        val incog = FieldPolicy.fromEditorInfo(
            info(InputType.TYPE_CLASS_TEXT, imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING),
        )
        assertTrue(incog.isIncognitoField)
        assertTrue(incog.isSensitiveField)
        assertFalse(incog.allowPrivateSnippets)
        assertTrue(incog.allowSuggestions)
        assertTrue(incog.allowAutoCorrect)
        assertNull(incog.disabledReason)

        // Direct Boot lock and null EditorInfo both gate text assist cleanly.
        val locked = FieldPolicy.fromEditorInfo(info(InputType.TYPE_CLASS_TEXT), isUserUnlocked = false)
        assertFalse(locked.allowSuggestions)
        assertEquals("Device locked (Direct Boot)", locked.disabledReason)

        val noField = FieldPolicy.fromEditorInfo(null)
        assertFalse(noField.allowSuggestions)
        assertEquals("No input field", noField.disabledReason)
    }
}
