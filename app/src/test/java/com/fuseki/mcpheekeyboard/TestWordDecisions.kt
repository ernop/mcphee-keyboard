package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.suggest.ActiveWordSlice
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import com.fuseki.mcpheekeyboard.suggest.WordDecision
import com.fuseki.mcpheekeyboard.suggest.WordQuestion
import com.fuseki.mcpheekeyboard.suggest.WordReading
import com.fuseki.mcpheekeyboard.suggest.joinsLetter

/** What becomes of [typed] after [textBefore] in an ordinary field where letters stand as touched, unless it is said otherwise. */
internal fun TapWordSuggester.decide(
    typed: String,
    textBefore: String = "",
    profile: String = "standard",
    kept: Boolean = false,
    seenWords: Set<String> = emptySet(),
    maxResults: Int = TapWordSuggester.ROW_WORDS,
    automaticCapitals: Boolean = false,
    expandsShorthands: Boolean = true,
    presses: List<TapStreamBuffer.Entry> = emptyList(),
    mayChange: Boolean = true,
    readings: MutableList<WordReading>? = null,
    forms: PersonalFormIndex = PersonalFormIndex.EMPTY,
    includeRow: Boolean = false,
): WordDecision {
    val question = WordQuestion(
        word = typed,
        previous = PersonalTypingModel.contextOf(textBefore),
        isLetterHere = joinsLetter(textBefore),
        presses = presses,
        mayChange = mayChange,
        lettersFollow = false,
        kept = kept,
        automaticCapitals = automaticCapitals,
        expandsShorthands = expandsShorthands,
        profile = profile,
        forms = forms,
    )
    return decide(question, seenWords, maxResults, readings, includeRow)
}

/** The words that [rawWord] could be once it has ended. */
internal fun TapWordSuggester.suggestForBoundary(
    rawWord: String,
    textBefore: String = "",
    profile: String = "standard",
    kept: Boolean = false,
    maxResults: Int = TapWordSuggester.ROW_WORDS,
    automaticCapitals: Boolean = false,
    expandsShorthands: Boolean = true,
    presses: List<TapStreamBuffer.Entry> = emptyList(),
    readings: MutableList<WordReading>? = null,
    forms: PersonalFormIndex = PersonalFormIndex.EMPTY,
): List<TapSuggestion> = decide(
    rawWord, textBefore, profile, kept, maxResults = maxResults, automaticCapitals = automaticCapitals,
    expandsShorthands = expandsShorthands, presses = presses, readings = readings, forms = forms,
).candidates

/** The row of suggestions while [rawWord] is typed. */
internal fun TapWordSuggester.suggest(
    rawWord: String,
    textBefore: String = "",
    profile: String = "standard",
    kept: Boolean = false,
    seenWords: Set<String> = emptySet(),
    maxResults: Int = TapWordSuggester.ROW_WORDS,
    presses: List<TapStreamBuffer.Entry> = emptyList(),
    forms: PersonalFormIndex = PersonalFormIndex.EMPTY,
): List<TapSuggestion> = decide(
    rawWord, textBefore, profile, kept, seenWords = seenWords, maxResults = maxResults, presses = presses, forms = forms, includeRow = true,
).row

/** What Space makes of [typed]: another word where the keyboard writes one, or these letters. */
internal fun TapWordSuggester.written(
    typed: String,
    textBefore: String = "",
    presses: List<TapStreamBuffer.Entry> = emptyList(),
    kept: Boolean = false,
    forms: PersonalFormIndex = PersonalFormIndex.EMPTY,
): String = decide(typed, textBefore, kept = kept, presses = presses, forms = forms).written

/** The word at the caret for a user who saved no forms with punctuation. */
internal fun TapWordSuggester.Companion.extractActiveWord(before: String, after: String): ActiveWordSlice? =
    extractActiveWord(before, after, PersonalFormIndex.EMPTY)

internal fun TypingShadow.activeWord(): String? = activeWord(PersonalFormIndex.EMPTY)

/** What the keyboard knows of a field that is left with [text] before the caret. */
internal fun leftWith(text: String): TypingShadow.Snapshot = TypingShadow().apply { syncFrom(text) }.snapshot
