package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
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

    val primaryHunspell: HunspellDictionary by lazy {
        HunspellDictionary.parse(
            readAsset("vendor/typo/en_US.aff"),
            readAsset("vendor/typo/en_US.dic"),
        )
    }

    val dict2026Hunspell: HunspellDictionary by lazy {
        HunspellDictionary.parse(
            readAsset("vendor/typo/en_US_2026.aff"),
            readAsset("vendor/typo/en_US_2026.dic"),
        )
    }

    val lexiconFilter: LexiconFilter by lazy {
        LexiconFilter.fromHunspell(primaryHunspell, dict2026Hunspell)
    }

    private fun readAsset(relativePath: String): String {
        val target = mcpheeRoot.resolve(relativePath)
        return Files.newInputStream(target).use { input ->
            McPheeAssetLoader.readStream(input, relativePath)
        }
    }
}
