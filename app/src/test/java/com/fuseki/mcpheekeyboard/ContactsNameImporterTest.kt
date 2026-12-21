package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.ContactsNameImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsNameImporterTest {

    @Test
    fun extractsCleanPersonNameTokensAndFiltersContactNoise() {
        val raw = listOf(
            "Dr. Jean-Luc Picard",
            "O'Brien",
            "mcdonald",
            "McDonald",
            "José García",
            "Katarzyna Kowalski (Work)",
            "alice@example.com",
            "555-0199",
            "J. R. Tolkien",
            "Acme Dental Clinic LLC",
            "DeVito",
            "ALVARADO",
        )
        val tokens = ContactsNameImporter.extractNameTokens(raw)
        val set = tokens.toSet()

        // Preserved clean person names with canonical casing & accent folding.
        for (expected in listOf(
            "Jean", "Luc", "Picard", "O'Brien", "McDonald", "Jose", "Garcia",
            "Katarzyna", "Kowalski", "Tolkien", "Acme", "DeVito", "Alvarado",
        )) {
            assertTrue("Expected '$expected' in $tokens", expected in set)
        }

        // Mixed-case McDonald must win over lowercase mcdonald.
        assertEquals(1, tokens.count { it.equals("mcdonald", ignoreCase = true) })
        assertTrue("McDonald" in set)

        // Noise, emails, numbers, single-letter initials, and titles must be stripped.
        for (excluded in listOf("Dr", "Work", "Dental", "Clinic", "LLC", "J", "R", "555", "alice@example.com")) {
            assertFalse("Expected '$excluded' to be excluded from $tokens", tokens.any { it.equals(excluded, ignoreCase = true) })
        }
    }

    @Test
    fun privateExclusionsDropOnlyTheirOwnSpellings() {
        val tokens = ContactsNameImporter.extractNameTokens(listOf("Glorp O'Brien", "Jean Glorpson"))
        assertEquals(listOf("Glorp", "Glorpson", "Jean", "O'Brien"), tokens)
        assertEquals(
            listOf("Glorpson", "Jean"),
            ContactsNameImporter.withoutExcluded(tokens, setOf("glorp", "o'brien")),
        )
        assertEquals(tokens, ContactsNameImporter.withoutExcluded(tokens, emptySet()))
    }
}
