package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.mcphee.SharedHunspellCache
import com.fuseki.mcpheekeyboard.suggest.Evidence
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.OneLetterWords
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.LexiconFilter
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.pow

internal object TestLexiconAssets {

    private val mcpheeRoot: Path = Path.of("src/main/assets/mcphee")

    val en30kText: String by lazy {
        Files.readString(mcpheeRoot.resolve("vendor/wordfreq/en-30k.txt"))
    }

    val bigramsText: String by lazy {
        Files.readString(mcpheeRoot.resolve("vendor/wordfreq/en-bigrams.txt"))
    }

    val commonNamesText: String by lazy {
        Files.readString(mcpheeRoot.resolve("vendor/names/common-names-en.txt"))
    }

    val commonNames: List<String> by lazy {
        LexiconConstants.parseCommonNames(commonNamesText)
    }

    private val appRoot: Path = Path.of("src/main/assets")

    val webListText: String by lazy { Files.readString(appRoot.resolve(LexiconConstants.WEB_LIST)) }

    val oneLetterWordsText: String by lazy { Files.readString(appRoot.resolve(OneLetterWords.ASSET)) }

    val meantWordRuleText: String by lazy { Files.readString(appRoot.resolve(MeantWordRule.ASSET)) }

    val meantWordRule: MeantWordRule by lazy { MeantWordRule.parse(meantWordRuleText) }

    private val loader = object : McPheeAssetLoader {
        override fun readBytes(relativePath: String): ByteArray =
            Files.readAllBytes(mcpheeRoot.resolve(relativePath))

        override fun readText(relativePath: String): String =
            String(readBytes(relativePath), Charsets.UTF_8)
    }

    val primaryHunspell: HunspellDictionary by lazy {
        HunspellDictionary.parseBytes(
            id = "en_US",
            affBytes = loader.readBytes("vendor/typo/en_US.aff"),
            dicBytes = loader.readBytes("vendor/typo/en_US.dic"),
        )
    }

    val dict2026Hunspell: HunspellDictionary by lazy {
        HunspellDictionary.parseBytes(
            id = "en_US_2026",
            affBytes = loader.readBytes("vendor/typo/en_US_2026.aff"),
            dicBytes = loader.readBytes("vendor/typo/en_US_2026.dic"),
        )
    }

    val lexiconFilter: LexiconFilter by lazy {
        LexiconFilter.fromHunspell(dict2026Hunspell)
    }

    val sharedAssets: SharedHunspellCache.LoadedDict by lazy {
        runBlocking { SharedHunspellCache.parseCanonical(loader) }
    }
}

@Serializable
internal data class IndexedWordInfo(
    val lower: String,
    val display: String,
    val rank: Int,
    val exactOnly: Boolean,
    val ambiguous: Boolean,
)

internal fun lexiconIndexedWords(
    filter: LexiconFilter = TestLexiconAssets.lexiconFilter,
    en30kText: String = TestLexiconAssets.en30kText,
    commonNamesText: String = TestLexiconAssets.commonNamesText,
    maxLen: Int = 20,
    includeLongLower: Boolean = true,
): List<IndexedWordInfo> {
    val res = McpheeNativeBridge.typingUtil(
        "lexiconIndexedWords",
        buildJsonObject {
            put("hunspellHandle", JsonPrimitive(filter.hunspellHandle))
            put("en30kText", JsonPrimitive(en30kText))
            put("commonNamesText", JsonPrimitive(commonNamesText))
            put("maxLen", JsonPrimitive(maxLen))
            put("includeLongLower", JsonPrimitive(includeLongLower))
        },
    ) ?: error("lexiconIndexedWords returned null")
    return McpheeNativeBridge.json.decodeFromJsonElement(res)
}

/** The app's rule with another [lead], and with other weights where [weight] gives one. */
internal fun ruleWith(lead: Float = TestLexiconAssets.meantWordRule.lead, weight: (MeantWordRule.Keys, Evidence) -> Float? = { _, _ -> null }): MeantWordRule {
    fun numbers(keys: MeantWordRule.Keys) = JsonObject(
        Evidence.entries.associate { kind ->
            Evidence.serializer().descriptor.getElementName(kind.ordinal) to
                JsonPrimitive(weight(keys, kind) ?: TestLexiconAssets.meantWordRule.weights(keys)[kind.ordinal])
        },
    )
    val weights = MeantWordRule.Keys.entries.associate { MeantWordRule.Keys.serializer().descriptor.getElementName(it.ordinal) to numbers(it) }
    val file = Json.parseToJsonElement(TestLexiconAssets.meantWordRuleText).jsonObject
    return MeantWordRule.parse(JsonObject(file + mapOf("lead" to JsonPrimitive(lead), "weights" to JsonObject(weights))).toString())
}

internal data class TouchChancesEvalResult(
    val points: List<FloatArray>,
    val keys: List<FloatArray>,
)

/** Evaluates Rust `TouchChances` at [points] and [keys] for [board] and optional calibrated [aims]. */
internal fun evalTouchChances(
    board: KeyGeometry,
    points: List<SwipePoint> = emptyList(),
    keys: List<Char> = emptyList(),
    aims: List<SwipePoint>? = null,
    strayPresses: Float = TestLexiconAssets.meantWordRule.strayPresses,
): TouchChancesEvalResult {
    val spread = TestLexiconAssets.meantWordRule.spread
    val args = buildJsonObject {
        put("geomSpec", board.toGeometrySpecJson())
        put("spreadX", JsonPrimitive(spread.x))
        put("spreadY", JsonPrimitive(spread.y))
        put("strayPresses", JsonPrimitive(strayPresses))
        if (aims != null) {
            put("aimX", JsonArray(aims.map { JsonPrimitive(it.x) }))
            put("aimY", JsonArray(aims.map { JsonPrimitive(it.y) }))
        }
        put(
            "points",
            JsonArray(
                points.map { pt ->
                    buildJsonObject {
                        put("x", JsonPrimitive(pt.x))
                        put("y", JsonPrimitive(pt.y))
                    }
                },
            ),
        )
        put("keys", JsonArray(keys.map { JsonPrimitive(it.toString()) }))
    }
    val res = McpheeNativeBridge.typingUtil("touchChancesEval", args)?.jsonObject
        ?: error("touchChancesEval returned null")
    val ptRows = McpheeNativeBridge.json.decodeFromJsonElement<List<List<Float>>>(res.getValue("points")).map { it.toFloatArray() }
    val keyRows = McpheeNativeBridge.json.decodeFromJsonElement<List<List<Float>>>(res.getValue("keys")).map { it.toFloatArray() }
    return TouchChancesEvalResult(ptRows, keyRows)
}

/** [word] typed on [board]: a tap in the middle of the key for each letter, or a pick from its popup for those at [picked]. */
internal fun typedOn(board: KeyGeometry, word: String, picked: Set<Int> = emptySet()): List<TapStreamBuffer.Entry> {
    val stream = TapStreamBuffer()
    val typed = word.mapIndexed { i, ch ->
        val low = ch.lowercaseChar()
        // An apostrophe has a key of its own, away from the letters.
        val isLetter = low in 'a'..'z'
        val letter = if (i in picked || !isLetter) low else board.tapLetterOf(low)
        val shown = if (ch.isUpperCase()) letter.uppercaseChar() else letter
        val place = if (isLetter) SwipePoint(board.keyX(low - 'a'), board.keyY(low - 'a')) else SwipePoint(9f, 2.5f)
        stream.recordChar(shown, place, chosen = i in picked)
        shown
    }
    return stream.pressesOf(typed.joinToString(""))
}

/** The presses behind [typed] at these places, one for each letter; null for a letter whose place is not known. */
internal fun pressesAt(typed: String, points: List<SwipePoint?>): List<TapStreamBuffer.Entry> {
    require(points.size == typed.length) { "${points.size} presses for ${typed.length} letters" }
    return typed.indices.map { TapStreamBuffer.Entry(typed[it], points[it], isSpace = false) }
}

/** Made-up messages of ordinary words, as most of what anyone writes: beside them a few uses of a word are few. */
internal fun PersonalTypingModel.Builder.addOrdinaryText() {
    val words = TestLexiconAssets.en30kText.lineSequence().filter { line -> line.length > 1 && line.all { it in 'a'..'z' } }.take(500).toList()
    var at = 0.0
    repeat(400) { message ->
        val text = List(10) {
            at = (at + 0.6180339887) % 1.0
            // As in any text, the first word of the list stands twice as often as the second.
            words[words.size.toDouble().pow(at).toInt() - 1]
        }
        addTypedText(text.joinToString(" "), sessionId = 10_000L + message)
    }
}

/** Three made-up messages, each of [words] between other words, so that those the dictionary lacks are learned. */
internal fun PersonalTypingModel.Builder.addThreeUses(vararg words: String) = addUses(3, *words)

/** As [addThreeUses], with only the first [count] messages. */
internal fun PersonalTypingModel.Builder.addUses(count: Int, vararg words: String) {
    words.forEachIndexed { i, word ->
        for ((message, text) in listOf("the $word is here", "one $word more", "about $word again").take(count).withIndex()) {
            addTypedText(text, sessionId = 20_000L + i * 3 + message)
        }
    }
}
