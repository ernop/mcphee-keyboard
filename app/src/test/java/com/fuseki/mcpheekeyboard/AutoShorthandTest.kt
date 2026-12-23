package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An automatic shorthand expands at Space even though its trigger is protected, except in drills. */
class AutoShorthandTest {

    private fun knowledgeWith(vararg rules: PersonalShorthandRule) = InMemoryPersonalKnowledge().also { knowledge ->
        knowledge.addCustomWord("w/o")
        for (r in rules) assertTrue(knowledge.upsertShorthand(r).valid)
    }

    private fun suggesterWith(vararg rules: PersonalShorthandRule): TapWordSuggester {
        val snap = knowledgeWith(*rules).snapshot()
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
    fun typingForwardExpandsAPunctuatedTriggerAtSpace() {
        val idx = knowledgeWith(sig).snapshot().formIndex
        val suggester = suggesterWith(sig)
        // Space on the typing path: the word comes from what the keyboard kept, not a field read.
        val shadow = TypingShadow()
        shadow.syncFrom("")
        for (ch in "see you /sig") shadow.type(ch.toString())
        val word = shadow.activeWord(idx)
        assertEquals("/sig", word)
        assertTrue(suggester.needsBoundaryAutoCorrectCheck(word!!, "standard", emptySet()))
        val top = suggester.suggestForBoundary(word, profile = "standard", prefixClause = shadow.textBeforeActiveWord(idx)).first()
        assertEquals("Best regards", top.word)
        assertTrue(TypingShadow.matchesLiveText(word, "you /sig", "", idx))
        shadow.replaceWord(word, top.word + " ", idx)
        assertEquals("see you Best regards ", shadow.textBeforeActiveWord(idx))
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
