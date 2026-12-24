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

    private val suggester by lazy {
        TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            rule = TestLexiconAssets.meantWordRule,
            commonNamesText = TestLexiconAssets.commonNamesText,
        ).also { it.updateUserLists(listOf("w/o"), emptyList()) }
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
        val forms = knowledgeWith(sig).snapshot().formIndex
        val top = suggester.suggestForBoundary("/sig", profile = "standard", forms = forms).first()
        assertEquals("Best regards", top.word)
        assertTrue(top.autoCommit)
        // A protected form without a rule stays as typed.
        assertEquals("w/o", suggester.written("w/o", forms = forms))
        // A reverted expansion is not offered again in the session.
        assertFalse(suggester.suggestForBoundary("/sig", profile = "standard", kept = true, forms = forms).any { it.word == "Best regards" })
    }

    @Test
    fun typingForwardExpandsAPunctuatedTriggerAtSpace() {
        val idx = knowledgeWith(sig).snapshot().formIndex
        // Space on the typing path: the word comes from what the keyboard kept, not a field read.
        val shadow = TypingShadow()
        shadow.syncFrom("")
        for (ch in "see you /sig") shadow.type(ch.toString())
        val word = shadow.activeWord(idx)
        assertEquals("/sig", word)
        val top = suggester.suggestForBoundary(word!!, profile = "standard", textBefore = shadow.textBeforeActiveWord(idx), forms = idx).first()
        assertEquals("Best regards", top.word)
        assertTrue(TypingShadow.matchesLiveText(word, "you /sig", "", idx))
        shadow.replaceWord(word, top.word + " ", idx)
        assertEquals("see you Best regards ", shadow.textBeforeActiveWord(idx))
    }

    @Test
    fun aShorthandIsWrittenOutOnlyInItsProfiles() {
        val forms = knowledgeWith(sig.copy(profiles = listOf("casual"))).snapshot().formIndex
        for ((profile, written) in listOf("casual" to "Best regards", "standard" to "/sig", "strict" to "/sig")) {
            assertEquals(profile, written, suggester.decide("/sig", profile = profile, forms = forms).written)
        }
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
        val forms = knowledgeWith(sig, omw).snapshot().formIndex
        assertEquals("on my way", suggester.suggestForBoundary("omw", profile = "standard", forms = forms).first().word)
        for (word in listOf("omw", "/sig")) {
            assertFalse(
                suggester.suggestForBoundary(word, profile = "standard", expandsShorthands = false, forms = forms)
                    .any { it.word == "on my way" || it.word == "Best regards" },
            )
        }
    }
}
