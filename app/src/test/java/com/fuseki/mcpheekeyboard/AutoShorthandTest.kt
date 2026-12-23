package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An automatic shorthand expands at Space even though its trigger is protected, except in drills. */
class AutoShorthandTest {

    private fun suggesterWith(vararg rules: PersonalShorthandRule): TapWordSuggester {
        val knowledge = InMemoryPersonalKnowledge()
        knowledge.addCustomWord("w/o")
        for (r in rules) assertTrue(knowledge.upsertShorthand(r).valid)
        val snap = knowledge.snapshot()
        return TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            commonNamesText = TestLexiconAssets.commonNamesText,
        ).also {
            it.updateUserLists(snap.customWords.values, snap.ignoredWords)
            it.updatePersonalFormIndex(snap.formIndex)
        }
    }

    private val sig = PersonalShorthandRule(
        id = "sh_sig",
        trigger = "/sig",
        expansion = "Best regards",
        activation = PersonalShorthandRule.ACTIVATION_AUTO,
        profiles = PersonalShorthandRule.ALL_PROFILES,
    )

    @Test
    fun aPunctuatedAutomaticTriggerExpandsThoughItIsProtected() {
        val suggester = suggesterWith(sig)
        assertTrue(suggester.needsBoundaryAutoCorrectCheck("/sig", "standard", emptySet()))
        val top = suggester.suggestForBoundary("/sig", profile = "standard").first()
        assertEquals("Best regards", top.word)
        assertTrue(top.autoCommit)
        // A protected form without a rule stays as typed.
        assertFalse(suggester.needsBoundaryAutoCorrectCheck("w/o", "standard", emptySet()))
        // A reverted expansion is not offered again in the session.
        assertFalse(suggester.suggestForBoundary("/sig", profile = "standard", sessionReverted = setOf("/sig")).any { it.word == "Best regards" })
    }

    @Test
    fun drillsDoNotExpandPersonalShorthands() {
        val omw = PersonalShorthandRule(
            id = "sh_omw",
            trigger = "omw",
            expansion = "on my way",
            activation = PersonalShorthandRule.ACTIVATION_AUTO,
            profiles = PersonalShorthandRule.ALL_PROFILES,
        )
        val suggester = suggesterWith(sig, omw)
        assertEquals("on my way", suggester.suggestForBoundary("omw", profile = "standard").first().word)
        for (word in listOf("omw", "/sig")) {
            assertFalse(
                suggester.suggestForBoundary(word, profile = "standard", autoShorthand = false)
                    .any { it.word == "on my way" || it.word == "Best regards" },
            )
        }
        assertFalse(suggester.needsBoundaryAutoCorrectCheck("/sig", "standard", emptySet(), autoShorthand = false))
    }
}
