package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What nobody asked for is said once: that recording stopped, that saved words cannot be read. It must be seen. */
class NoticeLineTest {

    private val line = NoticeLine()

    /** What stands there one after the other until nothing is left. */
    private fun shownInTurn() = generateSequence(line.shown ?: line.next()) { line.next() }.toList()

    @Test
    fun anAnswerShowsAtOnceAndReplacesTheOneBefore() {
        line.answer("Copied to clipboard")
        line.answer("Nothing inserted")
        assertEquals("Nothing inserted", line.shown)
        assertNull(line.next())
        assertTrue(line.isIdle)
    }

    @Test
    fun reportsComeOneAfterTheOther() {
        line.report("layout retired")
        line.report("typing is not recorded")
        line.report("saved words damaged")
        assertEquals(listOf("layout retired", "typing is not recorded", "saved words damaged"), shownInTurn())
        assertTrue(line.isIdle)
    }

    @Test
    fun aReportWaitsForTheAnswerInItsPlace() {
        line.answer("Copied to clipboard")
        line.report("typing is not recorded")
        assertEquals("Copied to clipboard", line.shown)
        assertEquals("typing is not recorded", line.next())
    }

    @Test
    fun aReportCutShortComesAgainBeforeTheOthers() {
        line.report("typing is not recorded")
        line.report("saved words damaged")
        assertEquals("typing is not recorded", line.next())
        line.answer("Added a word")
        assertEquals(listOf("Added a word", "typing is not recorded", "saved words damaged"), shownInTurn())
    }

    @Test
    fun aReportCutShortByHidingOrAnotherFieldComesAgain() {
        line.report("typing is not recorded")
        line.next()
        line.takeAway()
        assertNull(line.shown)
        assertEquals("typing is not recorded", line.next())
        assertNull("it had its time now", line.next())
    }

    @Test
    fun anAnswerCutShortIsOver() {
        line.answer("Copied to clipboard")
        line.takeAway()
        assertTrue(line.isIdle)
    }

    /** The same report again, as at each showing of the keyboard, does not queue up. */
    @Test
    fun aReportIsNotRepeatedWhileItWaitsOrShows() {
        line.report("typing is not recorded")
        line.report("typing is not recorded")
        line.next()
        line.report("typing is not recorded")
        assertEquals(listOf("typing is not recorded"), shownInTurn())
    }
}
