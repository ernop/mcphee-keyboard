package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.image.CardSizePreset
import com.fuseki.mcpheekeyboard.image.HandwritingFont
import com.fuseki.mcpheekeyboard.image.HandwritingLayoutPlanner
import com.fuseki.mcpheekeyboard.image.ImageGenConfig
import com.fuseki.mcpheekeyboard.image.ImageGenResult
import com.fuseki.mcpheekeyboard.image.ImagePromptPreset
import com.fuseki.mcpheekeyboard.image.ImageProvider
import com.fuseki.mcpheekeyboard.image.ImageProviderClient
import com.fuseki.mcpheekeyboard.image.InkColor
import com.fuseki.mcpheekeyboard.image.LocalHandwritingPresets
import com.fuseki.mcpheekeyboard.image.LocalHandwritingStyle
import com.fuseki.mcpheekeyboard.image.PaperStyle
import com.fuseki.mcpheekeyboard.image.PngStorageHelper
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32

class HandwritingAndImageGenTest {

    private val json = Json { ignoreUnknownKeys = true }

    /** Minimal valid 2x2 PNG bytes (with valid IHDR/IDAT/IEND magic + dimensions) for wire tests. */
    private fun makeMinimalValidPng(width: Int = 2, height: Int = 2): ByteArray {
        val out = ByteArrayOutputStream()
        // PNG signature
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun writeChunk(type: String, payload: ByteArray) {
            val lenBuf = ByteBuffer.allocate(4).putInt(payload.size).array()
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply {
                update(typeBytes)
                update(payload)
            }.value.toInt()
            out.write(lenBuf)
            out.write(typeBytes)
            out.write(payload)
            out.write(ByteBuffer.allocate(4).putInt(crc).array())
        }
        val ihdr = ByteBuffer.allocate(13)
            .putInt(width)
            .putInt(height)
            .put(8) // bit depth
            .put(6) // RGBA
            .put(0) // compression
            .put(0) // filter
            .put(0) // interlace
            .array()
        writeChunk("IHDR", ihdr)
        writeChunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    // -------------------------------------------------------------------------
    // Local Offline Handwriting Layout & Assets
    // -------------------------------------------------------------------------

    @Test
    fun allBundledOflHandwritingFontsAndLicenseFileExist() {
        val assetsDir = Path.of("src/main/assets")
        assertTrue(Files.isRegularFile(assetsDir.resolve("fonts/LICENSES.txt")))
        for (font in HandwritingFont.entries) {
            val fontFile = assetsDir.resolve(font.assetPath)
            assertTrue("Missing bundled font ${font.assetPath}", Files.isRegularFile(fontFile))
            assertTrue("Font file ${font.assetPath} should be non-empty", Files.size(fontFile) > 10_000L)
        }
    }

    @Test
    fun localLayoutPlannerPreservesExactWordsDeterministicallyAcrossPresets() {
        val prose = "Thank you for the afternoon walk along the ridge.\n\nMeet at 4:30? Check https://fuseki.net/very-long-unbroken-path-for-wrap-check — don't forget!"
        val fixedMeasure: (String, Float) -> Float = { s, sz -> s.length * sz * 0.52f }

        // Default font must be strong realistic Natural Pen and default card size must be Note 4:3
        val defaultStyle = LocalHandwritingStyle()
        assertEquals(HandwritingFont.NATURAL_PEN, defaultStyle.font)
        assertEquals(CardSizePreset.LANDSCAPE_4_3, defaultStyle.cardSize)

        for (preset in LocalHandwritingPresets.ALL) {
            val style = preset.applyTo(CardSizePreset.PORTRAIT_3_4)
            assertEquals("Preset must preserve user's chosen card size", CardSizePreset.PORTRAIT_3_4, style.cardSize)
            val plan1 = HandwritingLayoutPlanner.planLayout(prose, style, fixedMeasure)
            val plan2 = HandwritingLayoutPlanner.planLayout(prose, style, fixedMeasure)
            assertEquals("Deterministic layout required for ${preset.id}", plan1, plan2)
            assertTrue(plan1.widthPx >= 1080)
            assertTrue(plan1.heightPx in 600..4096)

            // Every non-whitespace character from the original prose must appear verbatim in order
            val expectedCompact = prose.filterNot { it.isWhitespace() }
            val actualCompact = plan1.words.joinToString("") { it.text }.filterNot { it.isWhitespace() }
            assertEquals("No characters may be dropped in ${preset.id}", expectedCompact, actualCompact)

            // Every word must stay within horizontal canvas bounds
            for (word in plan1.words) {
                val endX = word.x + fixedMeasure(word.text, plan1.fontSizePx)
                assertTrue("Word '${word.text}' exceeded canvas width in ${preset.id}", endX <= plan1.widthPx.toFloat())
            }
        }
    }

    @Test
    fun fixedCardSizesFillWholeCardForShortNotesAndExpandGracefullyForLongEssays() {
        val fixedMeasure: (String, Float) -> Float = { s, sz -> s.length * sz * 0.50f }
        val cardStyle = LocalHandwritingStyle(
            font = HandwritingFont.NATURAL_PEN,
            paper = PaperStyle.CREAM_COTTON,
            ink = InkColor.IRON_GALL,
            cardSize = CardSizePreset.LANDSCAPE_4_3,
        )
        val shortPlan = HandwritingLayoutPlanner.planLayout("See you at 5pm on the ridge!", cardStyle, fixedMeasure)
        assertEquals(1440, shortPlan.widthPx)
        assertEquals(1080, shortPlan.heightPx)
        assertTrue(
            "Short note must scale up large to fill the whole card (got ${shortPlan.fontSizePx}px)",
            shortPlan.fontSizePx >= 110f,
        )
        // Must never split normal words mid-word just to inflate font size
        val renderedTokens = shortPlan.words.map { it.text }
        assertEquals(listOf("See", "you", "at", "5pm", "on", "the", "ridge!"), renderedTokens)

        val mediumPlan = HandwritingLayoutPlanner.planLayout(
            "Thank you for the afternoon walk along the ridge. Let's meet again next Saturday at 4:30 if the weather stays clear.",
            cardStyle,
            fixedMeasure,
        )
        assertTrue("Short note font must be larger than medium paragraph font", shortPlan.fontSizePx > mediumPlan.fontSizePx)
        assertTrue("Medium paragraph must still render strong and large (got ${mediumPlan.fontSizePx}px)", mediumPlan.fontSizePx >= 64f)

        val longText = List(120) { "Clear handwriting keeps every single word legible on paper." }.joinToString(" ")
        val squareStyle = cardStyle.copy(cardSize = CardSizePreset.SQUARE_1080)
        val longPlan = HandwritingLayoutPlanner.planLayout(longText, squareStyle, fixedMeasure)
        assertEquals(1080, longPlan.widthPx)
        assertTrue("Long text should expand height cleanly rather than drop words", longPlan.heightPx >= 1080)
        assertEquals(
            longText.filterNot { it.isWhitespace() },
            longPlan.words.joinToString("") { it.text }.filterNot { it.isWhitespace() },
        )
    }

    // -------------------------------------------------------------------------
    // PNG Storage, Magic-Byte Sniffing & Config Serialization
    // -------------------------------------------------------------------------

    @Test
    fun pngStorageSniffsMagicBytesParsesIhdrAndSanitizesStems() {
        val png = makeMinimalValidPng(1440, 1080)
        assertEquals("image/png", PngStorageHelper.sniffImageMime(png))
        assertEquals(1440 to 1080, PngStorageHelper.parsePngDimensions(png))

        val normalized = PngStorageHelper.normalizeToPng(png)
        assertEquals(1440, normalized.widthPx)
        assertEquals(1080, normalized.heightPx)
        assertEquals(png.size, normalized.pngBytes.size)

        assertEquals("image/jpeg", PngStorageHelper.sniffImageMime(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertEquals("image/webp", PngStorageHelper.sniffImageMime("RIFF1234WEBP".toByteArray()))
        assertNull(PngStorageHelper.sniffImageMime("<html>502 Bad Gateway</html>".toByteArray()))

        // Over-134MP PNG fails closed before decode
        val hugePng = makeMinimalValidPng(16_000, 16_000)
        val hugeErr = runCatching { PngStorageHelper.normalizeToPng(hugePng) }.exceptionOrNull()
        assertNotNull(hugeErr)
        assertTrue(hugeErr!!.message!!.contains("134 MP"))

        assertEquals("my-note-2026.png", PngStorageHelper.sanitizeStem("my note: 2026?.png"))
    }

    @Test
    fun imageGenConfigIsolatesKeysPerProviderAndRendersOuterPrompts() {
        val raw = Files.readString(Path.of("../settings.example.json"))
        val full = LlmConfig.parseJson(raw)
        val img = full.effectiveImageGen()
        assertEquals(ImageProvider.GOOGLE_GEMINI, img.activeProvider)
        assertEquals("gemini-nano-banana-3", img.effectiveModel(ImageProvider.GOOGLE_GEMINI))
        assertEquals("gpt-image-2.6-sunburst", img.effectiveModel(ImageProvider.OPENAI_GPT_IMAGE))
        assertTrue(img.effectivePrompts().size >= 2)

        val keyed = img
            .withProviderSettings(ImageProvider.GOOGLE_GEMINI, "gemini-nano-banana-3", "", "google-secret-key")
            .withProviderSettings(ImageProvider.OPENAI_GPT_IMAGE, "gpt-image-2.6-flare", "", "openai-secret-key")
        assertEquals("google-secret-key", keyed.effectiveApiKey(ImageProvider.GOOGLE_GEMINI))
        assertEquals("openai-secret-key", keyed.effectiveApiKey(ImageProvider.OPENAI_GPT_IMAGE))
        assertEquals("", keyed.effectiveApiKey(ImageProvider.IDEOGRAM))
        assertTrue(keyed.isProviderConfigured(ImageProvider.GOOGLE_GEMINI))
        assertFalse(keyed.isProviderConfigured(ImageProvider.IDEOGRAM))

        assertEquals(
            "Write neatly:\n\nHello world!",
            ImageGenConfig.renderOuterPrompt("Write neatly:\n\n{{input}}", "Hello world!"),
        )
        assertEquals(
            "Write neatly\n\nHello world!",
            ImageGenConfig.renderOuterPrompt("Write neatly", "Hello world!"),
        )
    }

    // -------------------------------------------------------------------------
    // Per-Provider Wire Contracts (Matching MultiImageClient)
    // -------------------------------------------------------------------------

    @Test
    fun googleGeminiContractMatchesMultiImageClientAndSkipsThoughtParts() {
        val req = ImageProviderClient.buildGoogleGeminiRequest(
            baseUrl = ImageProvider.GOOGLE_GEMINI.defaultEndpointUrl,
            model = "gemini-nano-banana-3",
            apiKey = "AIzaTestKey",
            prompt = "Handwritten card",
            aspectRatio = "3:4",
            imageSize = "2K",
            thinkingLevel = "HIGH",
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-nano-banana-3:generateContent",
            req.url,
        )
        assertEquals("AIzaTestKey", req.headers["x-goog-api-key"])
        assertNull(req.headers["Authorization"])

        val body = json.parseToJsonElement(String(req.bodyBytes)).jsonObject
        val genCfg = body["generationConfig"]!!.jsonObject
        assertEquals("IMAGE", genCfg["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("3:4", genCfg["imageConfig"]!!.jsonObject["aspectRatio"]!!.jsonPrimitive.content)
        assertEquals("2K", genCfg["imageConfig"]!!.jsonObject["imageSize"]!!.jsonPrimitive.content)
        assertEquals("HIGH", genCfg["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content)
        assertFalse("Never send thinkingBudget", genCfg["thinkingConfig"]!!.jsonObject.containsKey("thinkingBudget"))

        // Nano Banana Pro omits thinkingConfig and rejects 8K
        val proReq = ImageProviderClient.buildGoogleGeminiRequest(
            baseUrl = ImageProvider.GOOGLE_GEMINI.defaultEndpointUrl,
            model = "gemini-3-pro-image",
            apiKey = "AIzaTestKey",
            prompt = "Card",
            aspectRatio = "3:4",
            imageSize = "4K",
            thinkingLevel = "MEDIUM",
        )
        val proBody = json.parseToJsonElement(String(proReq.bodyBytes)).jsonObject
        assertFalse(proBody["generationConfig"]!!.jsonObject.containsKey("thinkingConfig"))
        assertNotNull(
            runCatching {
                ImageProviderClient.buildGoogleGeminiRequest(
                    baseUrl = ImageProvider.GOOGLE_GEMINI.defaultEndpointUrl,
                    model = "gemini-3-pro-image",
                    apiKey = "AIzaTestKey",
                    prompt = "Card",
                    aspectRatio = "3:4",
                    imageSize = "8K",
                    thinkingLevel = "",
                )
            }.exceptionOrNull(),
        )

        // Response parser MUST skip thought=true inline images and extract real output image
        val realPng = makeMinimalValidPng(64, 48)
        val thoughtPng = makeMinimalValidPng(10, 10)
        val respJson = """
            {
              "candidates": [{
                "finishReason": "STOP",
                "content": {
                  "parts": [
                    { "thought": true, "inlineData": { "mimeType": "image/png", "data": "${Base64.getEncoder().encodeToString(thoughtPng)}" } },
                    { "inlineData": { "mimeType": "image/png", "data": "${Base64.getEncoder().encodeToString(realPng)}" } }
                  ]
                }
              }]
            }
        """.trimIndent()
        val parsed = ImageProviderClient.parseProviderResponse(
            ImageProvider.GOOGLE_GEMINI,
            "gemini-nano-banana-3",
            200,
            respJson,
        )
        assertTrue(parsed is ImageProviderClient.ParsedProviderOutput.InlineImage)
        val dims = PngStorageHelper.parsePngDimensions((parsed as ImageProviderClient.ParsedProviderOutput.InlineImage).bytes)
        assertEquals(64 to 48, dims)

        // Safety block surfaces readable refusal error
        val blocked = ImageProviderClient.parseProviderResponse(
            ImageProvider.GOOGLE_GEMINI,
            "gemini-nano-banana-3",
            200,
            """{"promptFeedback":{"blockReason":"SAFETY"}}""",
        )
        assertTrue(blocked is ImageProviderClient.ParsedProviderOutput.Error)
        assertEquals("IMG_SAFETY_REFUSED", (blocked as ImageProviderClient.ParsedProviderOutput.Error).error.code)
    }

    @Test
    fun openAiGptImageContractEnforcesSizesQualityAndNoInputFidelity() {
        val req = ImageProviderClient.buildOpenAiRequest(
            endpointUrl = ImageProvider.OPENAI_GPT_IMAGE.defaultEndpointUrl,
            model = "gpt-image-2.6-sunburst",
            apiKey = "sk-test",
            prompt = "Fountain pen card",
            aspectRatio = "3:4",
            quality = "xhigh",
        )
        assertEquals("Bearer sk-test", req.headers["Authorization"])
        val body = json.parseToJsonElement(String(req.bodyBytes)).jsonObject
        assertEquals("gpt-image-2.6-sunburst", body["model"]!!.jsonPrimitive.content)
        assertEquals("1152x1536", body["size"]!!.jsonPrimitive.content)
        assertEquals("xhigh", body["quality"]!!.jsonPrimitive.content)
        assertFalse("Never send input_fidelity on /generations", body.containsKey("input_fidelity"))

        // gpt-image-2 clamps xhigh down to high
        val req2 = ImageProviderClient.buildOpenAiRequest(
            endpointUrl = ImageProvider.OPENAI_GPT_IMAGE.defaultEndpointUrl,
            model = "gpt-image-2",
            apiKey = "sk-test",
            prompt = "Card",
            aspectRatio = "16:9",
            quality = "xhigh",
        )
        val body2 = json.parseToJsonElement(String(req2.bodyBytes)).jsonObject
        assertEquals("high", body2["quality"]!!.jsonPrimitive.content)
        assertEquals("2048x1152", body2["size"]!!.jsonPrimitive.content)

        // All mapped OpenAI aspect sizes satisfy OpenAI's constraints
        for (ar in listOf("1:1", "2:3", "3:2", "3:4", "4:3", "9:16", "16:9")) {
            val sz = ImageProviderClient.mapOpenAiSize(ar)
            assertTrue("Invalid OpenAI size $sz for $ar", ImageProviderClient.isValidOpenAiExplicitSize(sz))
        }
        assertFalse(ImageProviderClient.isValidOpenAiExplicitSize("3840x2160"))
        assertTrue(ImageProviderClient.isValidOpenAiExplicitSize("3824x2144"))

        // Prompt length fails closed above 32,000 chars
        val over = ImageProviderClient.validatePromptLength(
            ImageProvider.OPENAI_GPT_IMAGE,
            "gpt-image-2.6-sunburst",
            "a".repeat(32_001),
        )
        assertNotNull(over)
        assertEquals("IMG_PROMPT_TOO_LONG", over!!.code)
    }

    @Test
    fun xaiIdeogramRecraftAndBflContractsMatchMultiImageClient() {
        // xAI Grok 2.0: NEVER sends size/style; legacy 1.0 omits quality
        val xai2 = ImageProviderClient.buildXaiGrokRequest(
            ImageProvider.XAI_GROK.defaultEndpointUrl,
            "grok-imagine-image-2.0",
            "xai-key",
            "Card",
            "3:4",
            "medium",
        )
        val xai2Obj = json.parseToJsonElement(String(xai2.bodyBytes)).jsonObject
        assertFalse(xai2Obj.containsKey("size"))
        assertFalse(xai2Obj.containsKey("style"))
        assertEquals("medium", xai2Obj["quality"]!!.jsonPrimitive.content)
        assertEquals("2k", xai2Obj["resolution"]!!.jsonPrimitive.content)

        val xai1 = ImageProviderClient.buildXaiGrokRequest(
            ImageProvider.XAI_GROK.defaultEndpointUrl,
            "grok-imagine-image",
            "xai-key",
            "Card",
            "3:4",
            "medium",
        )
        val xai1Obj = json.parseToJsonElement(String(xai1.bodyBytes)).jsonObject
        assertFalse("Legacy grok-imagine-image must not send quality", xai1Obj.containsKey("quality"))

        // Ideogram 4.6 & 4.5 & V3: Api-Key header + multipart/form-data
        val ideo46 = ImageProviderClient.buildIdeogramRequest(
            ImageProvider.IDEOGRAM.defaultEndpointUrl,
            "ideogram-4-6",
            "ideo-key",
            "Exact card text",
            "3:4",
            "high",
            boundary = "TESTBOUNDARY",
        )
        assertEquals("https://api.ideogram.ai/v2/image/generate/ideogram-4-6", ideo46.url)
        assertEquals("ideo-key", ideo46.headers["Api-Key"])
        assertTrue(ideo46.contentType.startsWith("multipart/form-data; boundary=TESTBOUNDARY"))
        val ideo46Text = String(ideo46.bodyBytes)
        assertTrue(ideo46Text.contains("name=\"prompt\"\r\n\r\nExact card text"))
        assertTrue(ideo46Text.contains("name=\"size\"\r\n\r\n1728x2304"))

        val ideoV3 = ImageProviderClient.buildIdeogramRequest(
            ImageProvider.IDEOGRAM.defaultEndpointUrl,
            "ideogram-v3",
            "ideo-key",
            "Exact card text",
            "3:4",
            "high",
            boundary = "TESTBOUNDARY",
        )
        assertEquals("https://api.ideogram.ai/v1/ideogram-v3/generate", ideoV3.url)
        val ideoV3Text = String(ideoV3.bodyBytes)
        assertTrue(ideoV3Text.contains("name=\"aspect_ratio\"\r\n\r\n3x4"))
        assertTrue(ideoV3Text.contains("name=\"magic_prompt\"\r\n\r\nOFF"))

        // Ideogram unsafe image fails closed
        val unsafeIdeo = ImageProviderClient.parseProviderResponse(
            ImageProvider.IDEOGRAM,
            "ideogram-4-6",
            200,
            """{"generation_kind":"sampling","data":[{"is_image_safe":false,"url":null,"prompt":"x","resolution":"1728x2304","seed":1}]}""",
        )
        assertTrue(unsafeIdeo is ImageProviderClient.ParsedProviderOutput.Error)
        assertEquals("IMG_SAFETY_REFUSED", (unsafeIdeo as ImageProviderClient.ParsedProviderOutput.Error).error.code)

        // Recraft V4.1 omits style/substyle/artistic_level; V3 includes style=any
        val rec4 = ImageProviderClient.buildRecraftRequest(
            ImageProvider.RECRAFT.defaultEndpointUrl,
            "recraftv4_1_pro",
            "rec-key",
            "Card",
            "3:4",
        )
        val rec4Obj = json.parseToJsonElement(String(rec4.bodyBytes)).jsonObject
        assertFalse(rec4Obj.containsKey("style"))
        assertFalse(rec4Obj.containsKey("substyle"))
        assertEquals("3:4", rec4Obj["size"]!!.jsonPrimitive.content)

        val rec3 = ImageProviderClient.buildRecraftRequest(
            ImageProvider.RECRAFT.defaultEndpointUrl,
            "recraftv3",
            "rec-key",
            "Card",
            "3:4",
        )
        val rec3Obj = json.parseToJsonElement(String(rec3.bodyBytes)).jsonObject
        assertEquals("any", rec3Obj["style"]!!.jsonPrimitive.content)

        // BFL FLUX 3 adheres strictly to additionalProperties: false (no width/height/output_format)
        val bfl3 = ImageProviderClient.buildBflFluxRequest(
            ImageProvider.BFL_FLUX.defaultEndpointUrl,
            "flux-3-image",
            "bfl-key",
            "Card",
            "3:4",
            "high",
        )
        assertEquals("https://api.bfl.ai/v1/flux-3-image", bfl3.url)
        assertEquals("bfl-key", bfl3.headers["x-key"])
        val bfl3Obj = json.parseToJsonElement(String(bfl3.bodyBytes)).jsonObject
        assertEquals(setOf("prompt", "aspect_ratio", "resolution", "safety_tolerance"), bfl3Obj.keys)
        assertEquals("2K", bfl3Obj["resolution"]!!.jsonPrimitive.content)

        // BFL polling URL trust check prevents x-key leakage to external hosts
        assertTrue(ImageProviderClient.isTrustedBflPollingUrl("https://api.us.bfl.ai/v1/get_result?id=1", "https://api.bfl.ai/v1/flux-3-image"))
        assertFalse(ImageProviderClient.isTrustedBflPollingUrl("https://evil.example/poll", "https://api.bfl.ai/v1/flux-3-image"))
        assertFalse(ImageProviderClient.isTrustedBflPollingUrl("http://api.bfl.ai/v1/get_result", "https://api.bfl.ai/v1/flux-3-image"))
    }

    @Test
    fun endToEndLocalHttpTestsVerifyBflPollingIdeogramDownloadAndZeroKeyLeakage() = runBlocking {
        val samplePng = makeMinimalValidPng(320, 240)
        val bflPolls = AtomicInteger(0)
        val cdnSawApiKey = AtomicReference<String?>(null)
        val cdnSawXKey = AtomicReference<String?>(null)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        try {
            // 1. Ideogram multipart submit + CDN image download
            server.createContext("/v2/image/generate/ideogram-4-6") { ex ->
                val apiKey = ex.requestHeaders.getFirst("Api-Key")
                val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                val ok = apiKey == "ideo-secret" && body.contains("Hello Ernest")
                val resp = if (ok) {
                    """{"generation_kind":"sampling","generation_id":"g1","data":[{"url":"http://127.0.0.1:$port/cdn/img.png","prompt":"p","resolution":"320x240","is_image_safe":true,"seed":42}]}"""
                } else {
                    """{"error":"bad auth or body"}"""
                }
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(if (ok) 200 else 401, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }

            // 2. BFL FLUX 3 submit -> Pending -> Ready -> CDN image download
            server.createContext("/v1/flux-3-image") { ex ->
                val xKey = ex.requestHeaders.getFirst("x-key")
                val ok = xKey == "bfl-secret"
                val resp = if (ok) {
                    """{"id":"job-123","polling_url":"http://127.0.0.1:$port/v1/get_result?id=job-123"}"""
                } else {
                    """{"detail":"unauthorized"}"""
                }
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(if (ok) 200 else 401, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.createContext("/v1/get_result") { ex ->
                val xKey = ex.requestHeaders.getFirst("x-key")
                val attempt = bflPolls.incrementAndGet()
                val resp = when {
                    xKey != "bfl-secret" -> """{"detail":"missing x-key"}"""
                    attempt == 1 -> """{"id":"job-123","status":"Generating"}"""
                    else -> """{"id":"job-123","status":"Ready","result":{"sample":"http://127.0.0.1:$port/cdn/img.png"}}"""
                }
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(if (xKey == "bfl-secret") 200 else 401, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }

            // 3. Simulated CDN image host — MUST NOT receive any provider API keys!
            server.createContext("/cdn/img.png") { ex ->
                cdnSawApiKey.set(ex.requestHeaders.getFirst("Api-Key"))
                cdnSawXKey.set(ex.requestHeaders.getFirst("x-key"))
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, samplePng.size.toLong())
                ex.responseBody.use { it.write(samplePng) }
            }

            // 4. HTML proxy 502 endpoint
            server.createContext("/v1/images/generations") { ex ->
                val html = "<html><body><h1>502 Bad Gateway</h1></body></html>".toByteArray()
                ex.sendResponseHeaders(502, html.size.toLong())
                ex.responseBody.use { it.write(html) }
            }
            server.start()

            // Test Ideogram E2E
            val ideoCfg = ImageGenConfig().withProviderSettings(
                provider = ImageProvider.IDEOGRAM,
                model = "ideogram-4-6",
                endpointUrl = "http://127.0.0.1:$port",
                apiKey = "ideo-secret",
            )
            val ideoRes = ImageProviderClient.generateImage(ideoCfg, "Handwritten note: Hello Ernest")
            assertTrue("Expected Ideogram success, got $ideoRes", ideoRes is ImageGenResult.Success)
            ideoRes as ImageGenResult.Success
            assertEquals(320, ideoRes.widthPx)
            assertEquals(240, ideoRes.heightPx)
            assertNull("CDN download must NEVER receive Ideogram Api-Key", cdnSawApiKey.get())

            // Test BFL async poll E2E
            val bflCfg = ImageGenConfig().withProviderSettings(
                provider = ImageProvider.BFL_FLUX,
                model = "flux-3-image",
                endpointUrl = "http://127.0.0.1:$port",
                apiKey = "bfl-secret",
            )
            val bflRes = ImageProviderClient.generateImage(bflCfg, "Handwritten note: Hello Ernest")
            assertTrue("Expected BFL success, got $bflRes", bflRes is ImageGenResult.Success)
            bflRes as ImageGenResult.Success
            assertEquals(320, bflRes.widthPx)
            assertEquals(240, bflRes.heightPx)
            assertTrue("Expected at least 2 polls", bflPolls.get() >= 2)
            assertNull("CDN download must NEVER receive BFL x-key", cdnSawXKey.get())

            // Test HTML 502 proxy response fails cleanly without JSON exception
            val oaiCfg = ImageGenConfig().withProviderSettings(
                provider = ImageProvider.OPENAI_GPT_IMAGE,
                model = "gpt-image-2.6-sunburst",
                endpointUrl = "http://127.0.0.1:$port/v1/images/generations",
                apiKey = "sk-test",
            )
            val errRes = ImageProviderClient.generateImage(oaiCfg, "Hello")
            assertTrue(errRes is ImageGenResult.Error)
            errRes as ImageGenResult.Error
            assertEquals("IMG_HTTP_502", errRes.code)
            assertTrue(errRes.userMessage.contains("HTML"))
            assertTrue(errRes.retryable)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun imageProviderApiKeysBindToEndpointOriginAndClearOnOriginChange() {
        val initial = ImageGenConfig().withProviderSettings(
            provider = ImageProvider.OPENAI_GPT_IMAGE,
            model = "gpt-image-2.6-sunburst",
            endpointUrl = ImageProvider.OPENAI_GPT_IMAGE.defaultEndpointUrl,
            apiKey = "sk-real-prod-secret",
        )
        assertEquals("sk-real-prod-secret", initial.effectiveApiKey(ImageProvider.OPENAI_GPT_IMAGE))

        // Saving the pre-populated old API key against a different endpoint origin (e.g. LAN HTTP)
        // must clear the inherited key so secrets never leak to replacement servers.
        val movedToLan = initial.withProviderSettings(
            provider = ImageProvider.OPENAI_GPT_IMAGE,
            model = "gpt-image-2.6-sunburst",
            endpointUrl = "http://192.168.1.50:8080/v1/images/generations",
            apiKey = "sk-real-prod-secret",
        )
        assertEquals("", movedToLan.effectiveApiKey(ImageProvider.OPENAI_GPT_IMAGE))

        // Explicitly typing a NEW key for the new origin is accepted and bound to the new origin.
        val newLanKey = movedToLan.withProviderSettings(
            provider = ImageProvider.OPENAI_GPT_IMAGE,
            model = "gpt-image-2.6-sunburst",
            endpointUrl = "http://192.168.1.50:8080/v1/images/generations",
            apiKey = "lan-token-42",
        )
        assertEquals("lan-token-42", newLanKey.effectiveApiKey(ImageProvider.OPENAI_GPT_IMAGE))

        // Direct endpoint tamper in settings without updating apiKeyOriginsByProvider also refuses key reuse.
        val tampered = initial.copy(
            endpointsByProvider = mapOf(ImageProvider.OPENAI_GPT_IMAGE.id to "https://evil.example/v1/images"),
        )
        assertEquals("", tampered.effectiveApiKey(ImageProvider.OPENAI_GPT_IMAGE))
    }
}
