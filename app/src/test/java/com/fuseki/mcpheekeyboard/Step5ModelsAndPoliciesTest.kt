package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import com.fuseki.mcpheekeyboard.clipboard.ClipKind
import com.fuseki.mcpheekeyboard.llm.LlmClient
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.llm.LlmResult
import com.fuseki.mcpheekeyboard.llm.LlmWireFormat
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue(def.allowTelemetry)

        val priv = def.copy(isIncognitoField = true, allowPrivateSnippets = false, allowTelemetry = false)
        assertTrue(priv.isSensitiveField)
        assertFalse(priv.allowPrivateSnippets)
        assertFalse(priv.allowTelemetry)
    }
}
