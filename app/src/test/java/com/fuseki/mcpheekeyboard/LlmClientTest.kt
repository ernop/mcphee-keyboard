package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.image.ImageGenConfig
import com.fuseki.mcpheekeyboard.image.ImageGenResult
import com.fuseki.mcpheekeyboard.image.ImageProvider
import com.fuseki.mcpheekeyboard.image.ImageProviderClient
import com.fuseki.mcpheekeyboard.llm.LlmClient
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.llm.LlmResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class LlmClientTest {

    /** A header refuses a line break with an exception that quotes the key, and nobody catches it. */
    @Test
    fun aKeyWithALineBreakIsRefusedBeforeItReachesAHeader() = runBlocking {
        val key = "sk-one\nsk-two"
        val url = "http://127.0.0.1:9/v1"
        val text = LlmConfig(endpointUrl = url, model = "m").withApiKeyForCurrentOrigin(key)
        val image = ImageGenConfig(activeProvider = ImageProvider.OPENAI_GPT_IMAGE)
            .withProviderSettings(ImageProvider.OPENAI_GPT_IMAGE, model = "m", endpointUrl = url, apiKey = key)

        val textError = LlmClient.runRawPrompt(text, "p") as LlmResult.Error
        val imageError = ImageProviderClient.generateImage(image, "p") as ImageGenResult.Error
        assertEquals("LLM_KEY_UNUSABLE", textError.code)
        assertEquals("IMG_KEY_UNUSABLE", imageError.code)
        for (message in listOf(textError.userMessage, imageError.userMessage)) {
            assertFalse(message, "sk-" in message)
            assertTrue(message, message.endsWith("Nothing was sent."))
        }
    }

    @Test
    fun parsesSettingsExampleJsonAndRendersPromptTemplates() {
        val examplePath = Path.of("../settings.example.json")
        val raw = Files.readString(examplePath)
        val cfg = LlmConfig.parseJson(raw)
        assertTrue(cfg.isConfigured)
        assertEquals("qwen2.5:14b", cfg.model)
        assertTrue("Expected default writing actions", cfg.effectiveActions().size >= 5)

        val roundTrip = LlmConfig.parseJson(LlmConfig.toJson(cfg))
        assertEquals(cfg, roundTrip)

        assertEquals(
            "Tighten:\n\nHello world",
            LlmConfig.renderPrompt("Tighten:\n\n{{input}}", "Hello world"),
        )
        assertEquals(
            "Summarize\n\nBody text",
            LlmConfig.renderPrompt("Summarize", "Body text"),
        )
    }

    @Test
    fun validatesHttpsAndPrivateLanHttpOnly() {
        assertNull(LlmClient.validateEndpointUrl("https://api.openai.com/v1/chat/completions"))
        assertNull(LlmClient.validateEndpointUrl("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"))
        assertNull(LlmClient.validateEndpointUrl("http://192.168.1.50:11434/v1/chat/completions"))
        assertNull(LlmClient.validateEndpointUrl("http://127.0.0.1:8080/v1/chat/completions"))
        assertNull(LlmClient.validateEndpointUrl("http://10.0.0.12:11434/v1/chat/completions"))
        assertNull(LlmClient.validateEndpointUrl("http://100.88.1.2:11434/v1/chat/completions"))
        assertNull(LlmClient.validateEndpointUrl("http://pc.local:11434/v1/chat/completions"))

        val blankErr = LlmClient.validateEndpointUrl("")
        assertNotNull(blankErr)
        assertEquals("LLM_NOT_CONFIGURED", blankErr!!.code)

        val insecureErr = LlmClient.validateEndpointUrl("http://api.openai.com/v1/chat/completions")
        assertNotNull(insecureErr)
        assertEquals("LLM_INSECURE_HTTP", insecureErr!!.code)
        assertFalse(insecureErr.retryable)

        val badUrlErr = LlmClient.validateEndpointUrl("not a url")
        assertNotNull(badUrlErr)
        assertEquals("LLM_INVALID_URL", badUrlErr!!.code)
    }

    @Test
    fun parsesOpenAiResponsesAndSafelyHandlesHtmlProxyErrors() {
        val okJson = """
            {
              "id": "chatcmpl-1",
              "model": "gemini-2.5-flash",
              "choices": [
                { "index": 0, "message": { "role": "assistant", "content": "  Clean rewritten text.  " } }
              ]
            }
        """.trimIndent()
        val ok = LlmClient.parseChatCompletionResponse(200, okJson, "gemini-2.5-flash", 420L)
        assertTrue(ok is LlmResult.Success)
        ok as LlmResult.Success
        assertEquals("Clean rewritten text.", ok.outputText)
        assertEquals(420L, ok.latencyMs)
        assertEquals("gemini-2.5-flash", ok.model)

        // Nginx HTML 502 must never throw a JSON parse exception
        val html502 = "<html><head><title>502 Bad Gateway</title></head><body><h1>502 Bad Gateway</h1></body></html>"
        val err502 = LlmClient.parseChatCompletionResponse(502, html502, "qwen2.5:14b", 120L)
        assertTrue(err502 is LlmResult.Error)
        err502 as LlmResult.Error
        assertEquals("LLM_HTTP_502", err502.code)
        assertTrue(err502.retryable)
        assertTrue(err502.userMessage.contains("HTML"))

        // Structured 401 auth error
        val err401Json = """{"error":{"message":"Incorrect API key provided","type":"invalid_request_error"}}"""
        val err401 = LlmClient.parseChatCompletionResponse(401, err401Json, "gpt-4o-mini", 95L)
        assertTrue(err401 is LlmResult.Error)
        err401 as LlmResult.Error
        assertEquals("LLM_HTTP_401", err401.code)
        assertFalse(err401.retryable)
        assertTrue(err401.userMessage.contains("Incorrect API key"))

        // Non-JSON 200 OK
        val nonJson200 = LlmClient.parseChatCompletionResponse(200, "<html>login</html>", "m", 50L)
        assertTrue(nonJson200 is LlmResult.Error)
        assertEquals("LLM_NON_JSON_RESPONSE", (nonJson200 as LlmResult.Error).code)

        // Empty assistant content
        val emptyOk = LlmClient.parseChatCompletionResponse(
            200,
            """{"choices":[{"message":{"content":"   "}}]}""",
            "m",
            50L,
        )
        assertTrue(emptyOk is LlmResult.Error)
        assertEquals("LLM_EMPTY_OUTPUT", (emptyOk as LlmResult.Error).code)
    }

    @Test
    fun blocksRedirectsClearsKeysOnOriginChangeAndSurvivesMalformedJsonErrors() {
        // Switching providers or targeting any plain HTTP preset must clear retained API keys.
        assertTrue(LlmConfig.shouldClearApiKeyOnEndpointChange(LlmConfig.PRESET_OPENAI_URL, LlmConfig.PRESET_OLLAMA_URL))
        assertTrue(LlmConfig.shouldClearApiKeyOnEndpointChange(LlmConfig.PRESET_OPENAI_URL, LlmConfig.PRESET_GEMINI_URL))
        assertTrue(LlmConfig.shouldClearApiKeyOnEndpointChange(LlmConfig.PRESET_OLLAMA_URL, LlmConfig.PRESET_OLLAMA_URL))
        assertFalse(
            LlmConfig.shouldClearApiKeyOnEndpointChange(
                "https://api.openai.com/v1/chat/completions",
                "https://api.openai.com/v1/responses",
            ),
        )
        assertEquals("https://api.openai.com:443", LlmConfig.originOf(LlmConfig.PRESET_OPENAI_URL))

        // HTTP 3xx redirects are blocked explicitly.
        val redirect = LlmClient.parseChatCompletionResponse(302, "", "m", 20L)
        assertTrue(redirect is LlmResult.Error)
        redirect as LlmResult.Error
        assertEquals("LLM_REDIRECT_BLOCKED", redirect.code)
        assertFalse(redirect.retryable)

        // Malformed non-primitive JSON shapes (e.g. FastAPI {"detail":[]}) must never throw.
        val arrayDetail = LlmClient.parseChatCompletionResponse(422, """{"detail":[{"msg":"bad"}]}""", "m", 30L)
        assertTrue(arrayDetail is LlmResult.Error)
        assertEquals("LLM_HTTP_422", (arrayDetail as LlmResult.Error).code)

        val nonPrimitiveModel = LlmClient.parseChatCompletionResponse(
            200,
            """{"model":["unexpected"],"choices":[{"message":{"content":"OK"}}]}""",
            "fallback-model",
            30L,
        )
        assertTrue(nonPrimitiveModel is LlmResult.Success)
        assertEquals("fallback-model", (nonPrimitiveModel as LlmResult.Success).model)

        // Bodyless HTTP 401 preserves status & auth guidance; plaintext errors do not echo secret text.
        val bodyless401 = LlmClient.parseChatCompletionResponse(401, "", "m", 15L)
        assertTrue(bodyless401 is LlmResult.Error)
        bodyless401 as LlmResult.Error
        assertEquals("LLM_HTTP_401", bodyless401.code)
        assertFalse(bodyless401.retryable)

        val plainErr = LlmClient.parseChatCompletionResponse(500, "Bearer sk-secret-token-123", "m", 15L)
        assertTrue(plainErr is LlmResult.Error)
        assertFalse((plainErr as LlmResult.Error).userMessage.contains("sk-secret-token-123"))

        // Verify Android backup exclusion rules exist and exclude all SQLite DBs and app files (including settings.json & clipboard_images).
        val backupXml = Files.readString(Path.of("src/main/res/xml/backup_rules.xml"))
        val extractXml = Files.readString(Path.of("src/main/res/xml/data_extraction_rules.xml"))
        assertTrue(backupXml.contains("""domain="database" path="." """))
        assertTrue(backupXml.contains("""domain="file" path="." """))
        assertTrue(extractXml.contains("""domain="database" path="." """))
        assertTrue(extractXml.contains("""domain="file" path="." """))
    }
}
