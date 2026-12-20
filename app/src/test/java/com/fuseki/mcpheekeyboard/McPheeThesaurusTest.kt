package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeStorage
import com.fuseki.mcpheekeyboard.mcphee.McPheeThesaurus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class McPheeThesaurusTest {

    private fun makeEngine(onRead: (String) -> Unit = {}): McPheeEngine {
        val assetRoot = Path.of("src/main/assets/mcphee")
        val loader = object : McPheeAssetLoader {
            override fun readBytes(relativePath: String): ByteArray {
                val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
                onRead(clean)
                return Files.readAllBytes(assetRoot.resolve(clean))
            }

            override fun readText(relativePath: String): String =
                String(readBytes(relativePath), Charsets.UTF_8)
        }
        val storage = object : McPheeStorage {
            private val map = linkedMapOf<String, String>()
            override fun getItem(key: String): String? = map[key]
            override fun setItem(key: String, value: String) { map[key] = value }
            override fun removeItem(key: String) { map.remove(key) }
        }
        val logger = object : McPheeLogger {
            override fun info(msg: String) {}
            override fun error(msg: String, t: Throwable?) { t?.printStackTrace() }
        }
        return McPheeEngine(loader, storage, logger)
    }

    @Test
    fun thesaurusLoadsLazilyAndMatchesInflectionsAndAncestry() = runBlocking {
        // initialize() reads assets from several Dispatchers.Default threads at once.
        val readPaths: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        val engine = makeEngine { readPaths.add(it) }
        try {
            engine.initialize()
            assertFalse(
                "en-thesaurus.txt must stay lazy-loaded and not read at initialize()",
                readPaths.any { it.contains("en-thesaurus.txt") },
            )

            // Verify origin bug fixes on narrative, subject, object, zero, defeat, story.
            assertEquals("fr", engine.wordOrigin("narrative")?.code)
            assertEquals("fr", engine.wordOrigin("subject")?.code)
            assertEquals("fr", engine.wordOrigin("subjected")?.code)
            assertEquals("fr", engine.wordOrigin("object")?.code)
            assertEquals("ar", engine.wordOrigin("zero")?.code)

            val origRep = engine.originReport("We will defeat the enemy and tell a story.")
            val defeatSugg = origRep.suggestions.firstOrNull { it.key == "defeat" }
            assertFalse(
                "defeat must not suggest informal 'licking'",
                defeatSugg?.alternatives.orEmpty().contains("licking"),
            )
            val storySugg = origRep.suggestions.firstOrNull { it.key == "story" }
            assertFalse(
                "story must not suggest Romance 'narrative' as Anglo-Saxon",
                storySugg?.alternatives.orEmpty().contains("narrative"),
            )

            // Past participle ("Britain was conquered")
            val part = engine.lookupSynonyms("conquered", prevWord = "was")
            assertNotNull(part)
            assertTrue("en-thesaurus.txt loads on first lookupSynonyms()", readPaths.any { it.contains("en-thesaurus.txt") })
            assertEquals("conquer", part!!.lemma)
            assertEquals("part", part.slot)
            assertEquals("fr", part.origin?.code)
            assertEquals("la", part.origin?.deepCode)
            assertTrue(part.origin?.ancestry.orEmpty().contains("Old French"))
            val partGerm = part.senses.flatMap { it.groups }.filter { it.id == "germanic" }.flatMap { it.items }.map { it.text }.toSet()
            assertTrue("expected overrun/overcome/overthrown in $partGerm", partGerm.contains("overrun") && partGerm.contains("overcome") && partGerm.contains("overthrown"))

            // Simple past ("Rome conquered Britain")
            val past = engine.lookupSynonyms("conquered", prevWord = "rome")!!
            assertEquals("past", past.slot)
            val pastGerm = past.senses.flatMap { it.groups }.filter { it.id == "germanic" }.flatMap { it.items }.map { it.text }.toSet()
            assertTrue("expected overran/overcame/overthrew in $pastGerm", pastGerm.contains("overran") && pastGerm.contains("overcame") && pastGerm.contains("overthrew"))

            // Plural noun ("the stories")
            val stories = engine.lookupSynonyms("stories", prevWord = "the")!!
            assertEquals("story", stories.lemma)
            assertEquals("plural", stories.slot)
            val storyGerm = stories.senses.flatMap { it.groups }.filter { it.id == "germanic" }.flatMap { it.items }.map { it.text }.toSet()
            assertTrue("expected tales in $storyGerm", storyGerm.contains("tales"))

            // ALL CAPS preservation
            val caps = engine.lookupSynonyms("CONQUERED", prevWord = "WAS")!!
            val capsGerm = caps.senses.flatMap { it.groups }.filter { it.id == "germanic" }.flatMap { it.items }.map { it.text }.toSet()
            assertTrue("expected OVERRUN in $capsGerm", capsGerm.contains("OVERRUN"))

            // Contextual AI normalization re-classifies LLM mistakes against verified Wiktionary origins
            val aiRaw = """```json
{"germanic": ["subjugated", "overrun"], "romance": ["beaten", "vanquished"], "greek": [], "other": []}
```"""
            val normGroups = engine.normalizeContextualSynonyms("conquered", aiRaw)
            assertNotNull(normGroups)
            val aiGerm = normGroups!!.firstOrNull { it.id == "germanic" }?.items.orEmpty().map { it.text }.toSet()
            val aiRom = normGroups.firstOrNull { it.id == "romance" }?.items.orEmpty().map { it.text }.toSet()
            assertTrue(aiGerm.contains("overrun") && aiGerm.contains("beaten") && !aiGerm.contains("subjugated"))
            assertTrue(aiRom.contains("subjugated") && aiRom.contains("vanquished") && !aiRom.contains("beaten"))

            // Non-JSON LLM output returns null cleanly (never crashes)
            assertNull(engine.normalizeContextualSynonyms("conquered", "<html>502 Bad Gateway</html>"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun extractTargetWordSpanHandlesSelectionAndCaret() {
        val text = "Britain was conquered by Rome. Later they conquered Gaul."
        val caretSpan = McPheeThesaurus.extractTargetWordSpan(text, 15, 15)
        assertNotNull(caretSpan)
        assertEquals("conquered", caretSpan!!.word)
        assertEquals(12, caretSpan.start)
        assertEquals(21, caretSpan.end)
        assertEquals("was", caretSpan.prevWord)
        assertEquals("Britain was conquered by Rome.", caretSpan.sentence)

        val selSpan = McPheeThesaurus.extractTargetWordSpan(text, 42, 51)
        assertNotNull(selSpan)
        assertEquals("conquered", selSpan!!.word)
        assertEquals("they", selSpan.prevWord)
        assertEquals("Later they conquered Gaul.", selSpan.sentence)

        assertNull(McPheeThesaurus.extractTargetWordSpan(text, 12, 25))
    }

    @Test
    fun missingOriginsAssetFailsLoudlyInsteadOfSilentlyReturningEmpty() = runBlocking {
        val assetRoot = Path.of("src/main/assets/mcphee")
        val loader = object : McPheeAssetLoader {
            override fun readBytes(relativePath: String): ByteArray {
                val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
                if (clean.contains("en-origins.txt")) {
                    throw java.io.FileNotFoundException("Simulated missing en-origins.txt")
                }
                return Files.readAllBytes(assetRoot.resolve(clean))
            }

            override fun readText(relativePath: String): String =
                String(readBytes(relativePath), Charsets.UTF_8)
        }
        val storage = object : McPheeStorage {
            override fun getItem(key: String): String? = null
            override fun setItem(key: String, value: String) {}
            override fun removeItem(key: String) {}
        }
        val logger = object : McPheeLogger {
            override fun info(msg: String) {}
            override fun error(msg: String, t: Throwable?) {}
        }
        val engine = McPheeEngine(loader, storage, logger)
        var failed = false
        try {
            engine.initialize()
        } catch (t: Throwable) {
            failed = t.message?.contains("en-origins.txt") == true || t is java.io.FileNotFoundException
        } finally {
            engine.close()
        }
        assertTrue("initialize() must fail loudly when en-origins.txt is missing", failed)
    }
}
