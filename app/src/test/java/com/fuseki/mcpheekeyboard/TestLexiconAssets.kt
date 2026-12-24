package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.swipe.LexiconFilter
import java.nio.file.Files
import java.nio.file.Path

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
        com.fuseki.mcpheekeyboard.swipe.LexiconConstants.parseCommonNames(commonNamesText)
    }

    val meantWordRuleText: String by lazy { Files.readString(Path.of("src/main/assets").resolve(MeantWordRule.ASSET)) }

    val meantWordRule: MeantWordRule by lazy { MeantWordRule.parse(meantWordRuleText) }

    private val loader = object : McPheeAssetLoader {
        override fun readBytes(relativePath: String): ByteArray =
            Files.readAllBytes(mcpheeRoot.resolve(relativePath))

        override fun readText(relativePath: String): String =
            String(readBytes(relativePath), Charsets.UTF_8)
    }

    val primaryHunspell: HunspellDictionary by lazy {
        val (aff, dic) = McPheeAssetLoader.readHunspellPair(loader, "vendor/typo/en_US.aff", "vendor/typo/en_US.dic")
        HunspellDictionary.parse(aff, dic)
    }

    val dict2026Hunspell: HunspellDictionary by lazy {
        val (aff, dic) = McPheeAssetLoader.readHunspellPair(loader, "vendor/typo/en_US_2026.aff", "vendor/typo/en_US_2026.dic")
        HunspellDictionary.parse(aff, dic)
    }

    val lexiconFilter: LexiconFilter by lazy {
        LexiconFilter.fromHunspell(dict2026Hunspell)
    }
}
