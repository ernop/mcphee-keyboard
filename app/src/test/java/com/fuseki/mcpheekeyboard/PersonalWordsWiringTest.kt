package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Saved words and contacts' names go from the personal store to the tap and swipe engines, and nowhere
 * else do they come from. The checker knows them by lowercase keys only and does not tell the two apart.
 */
class PersonalWordsWiringTest {

    private fun functionsWith(call: Regex) = ServiceSource.functions.filterValues { call.containsMatchIn(it) }.keys

    @Test
    fun theServiceHandsNoWordsToTheEnginesAndTakesNoneFromTheChecker() {
        assertEquals(emptySet<String>(), functionsWith(Regex("""SwipeEngineHolder\.update\w*(Words|Lists|Knowledge)\(""")))
        assertEquals(emptySet<String>(), functionsWith(Regex("""\.dictSummary\(\)""")))
    }
}
