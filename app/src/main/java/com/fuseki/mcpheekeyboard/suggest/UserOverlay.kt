package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import java.util.Locale

/** A word with a capital further in (`iPhone`) has a form of its own, which the start of a sentence does not change. */
internal fun hasInnerCapital(word: String): Boolean = word.drop(1).any { it.isUpperCase() }

/** Which letters of [word] behind the first are capitals; words that differ in their marks only can be compared by it. */
internal fun innerCapitals(word: String): List<Boolean> = word.filter { it.isLetter() }.drop(1).map { it.isUpperCase() }

/** [phrase] as the start of a sentence, or a Shift before it, writes it. */
internal fun withFirstCapital(phrase: String): String =
    if (hasInnerCapital(phrase.substringBefore(' '))) phrase else phrase.replaceFirstChar { it.titlecase(Locale.US) }

/** The user's saved words, ignored words and contact names, keyed as the tap and swipe engines look them up. */
internal class UserOverlay(
    customWords: Collection<String>,
    ignoredWords: Collection<String>,
    contactNames: Collection<String>,
) {
    val customLowerToDisplay: Map<String, String>
    val ignoredLower: Set<String>

    /** Contacts that are neither saved nor ignored, and the same by their letters alone (`obrien` for `O'Brien`). */
    val contactLowerToDisplay: Map<String, String>
    val contactLettersToDisplay: Map<String, String>

    init {
        val custom = LinkedHashMap<String, String>(customWords.size)
        for (raw in customWords) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            custom.putIfAbsent(LexiconConstants.userListKey(trimmed), trimmed)
        }
        val ignored = HashSet<String>(ignoredWords.size)
        for (raw in ignoredWords) {
            val low = LexiconConstants.userListKey(raw)
            if (low.isNotEmpty()) ignored.add(low)
        }
        val contactsByKey = LinkedHashMap<String, String>(contactNames.size)
        val contactsByLetters = LinkedHashMap<String, String>(contactNames.size)
        for (raw in contactNames) {
            val trimmed = raw.trim()
            val low = LexiconConstants.userListKey(trimmed)
            if (custom.containsKey(low) || ignored.contains(low)) continue
            val letters = LexiconConstants.nameLettersKey(trimmed)
            if (letters.length < 2) continue
            contactsByKey.putIfAbsent(low, trimmed)
            contactsByLetters.putIfAbsent(letters, trimmed)
        }
        customLowerToDisplay = custom
        ignoredLower = ignored
        contactLowerToDisplay = contactsByKey
        contactLettersToDisplay = contactsByLetters
    }

    /**
     * How the user writes a word, wherever a tap or a swipe offers it: as saved, else as learned, else
     * as a contact's name, else null, for the dictionary's form. Learned is the form that accepts of
     * this very correction show ([accepted]), else the usual one in the user's own texts.
     *
     * [key] is the word in lowercase, [letters] the dictionary's key for it, which has no apostrophe for
     * a name (`obrien`). A contact does not respell an ordinary word that has its letters (`will`).
     */
    fun formOf(
        key: String,
        letters: String,
        learned: PersonalTypingModel,
        isOrdinaryWord: (String) -> Boolean,
        accepted: String? = null,
    ): String? {
        (customLowerToDisplay[key] ?: customLowerToDisplay[letters] ?: accepted)?.let { return it }
        if (key !in ignoredLower) learned.displayForLearnedWord(key)?.let { return it }
        fun contact(word: String): String? =
            if (isOrdinaryWord(word)) null else contactLowerToDisplay[word] ?: contactLettersToDisplay[word]
        return contact(key) ?: contact(letters)
    }

    companion object {
        val EMPTY = UserOverlay(emptyList(), emptyList(), emptyList())
    }
}
