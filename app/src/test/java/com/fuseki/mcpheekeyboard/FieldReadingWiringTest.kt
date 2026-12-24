package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The service feeds [EnteredTextTest]'s tracker with every edit and every change, and typing waits for none of it. */
class FieldReadingWiringTest {

    private fun assertInOrder(function: String, vararg parts: String) {
        val body = ServiceSource.function(function)
        val places = parts.map { part -> body.indexOf(part).also { assertTrue("$function has no $part", it >= 0) } }
        assertEquals(places.sorted(), places)
    }

    @Test
    fun everyEditGoesThroughTheCountedConnection() {
        val service = ServiceSource.functions.values.joinToString("\n")
        assertEquals(1, Regex("""super\.getCurrentInputConnection\(\)""").findAll(service).count())
        assertTrue("MeteredInputConnection(host, editMeter, fieldEdits)" in ServiceSource.function("getCurrentInputConnection"))
        assertFalse("another way to the app", "currentInputBinding" in service)
    }

    @Test
    fun theFieldIsReadAfterEveryReportOfTheAppAndNeverOnTheUiThread() {
        assertInOrder("onUpdateSelection", "editMeter.onReport(", "selectingAll?.let {", "readFieldSoon()", "val activeSwipe")
        val update = ServiceSource.function("onUpdateSelection")
        for (read in listOf("readField(", "readFieldNow(", "readExtractedText(")) assertFalse(read, read in update)
        assertTrue("withContext(icReadDispatcher) { readField(" in ServiceSource.function("readFieldSoon"))
        assertInOrder("onStartInputView", "openTelemetrySessionIfNeeded(", "readFieldSoon()", "maybeApplyPendingWriterReturn()")
        assertInOrder("openTelemetrySessionIfNeeded", "enteredText = EnteredText(", "repo.beginSession(", "readFieldSoon()")
    }

    @Test
    fun anOlderReadNeverFollowsANewerOne() {
        assertInOrder("readFieldNow", "fieldReadJob?.cancel()", "readField(ic)")
        val waiting = ServiceSource.functions.filterKeys { it !in setOf("readField", "readFieldNow", "readFieldSoon") }
        for ((name, body) in waiting) assertFalse("$name reads past a read under way", Regex("""\breadField\(""") in body)
    }

    @Test
    fun aReadThatOutlivesItsSessionOrItsPrivacyIsDropped() {
        assertTrue("session === enteredText" in ServiceSource.function("readFieldSoon"))
        assertInOrder("observeField", "if (!shouldRecordTelemetry()) return", "enteredText.observe(reading)")
    }

    /** Between two reads of one loop the user can have gone on to a password field. */
    @Test
    fun everyReadAsksFirstWhetherTheFieldMayBeRead() {
        assertInOrder("readFieldSoon", "while (", "!telemetrySessionOpen || !shouldRecordTelemetry()) return@launch", "readField(ic")
    }

    @Test
    fun aMessageIsRecordedOnceWhetherEnterOrTheAppSentIt() {
        assertInOrder(
            "observeField", "messageIdentity.onFieldTextObserved(reading.text)", "} else if (left != null",
            "trigger = \"app_cleared\"", "messageId = currentMessageId", "startNewMessage()",
        )
        assertInOrder(
            "performEnter", "observeField(sending)", "ic.performEditorAction(action)", "trigger = \"enter_send\"",
            "afterSend?.let(enteredText::observe)", "messageIdentity.onSendResult(",
        )
    }

    /** A chat can send on a line break or a key as well as on the action ([EnteredTextTest]). */
    @Test
    fun theFieldIsReadBeforeEnterDoesAnythingOfItsKind() {
        val before = ServiceSource.function("performEnter").substringBefore("WordEnd.Enter.ACTION")
        for (step in listOf("shouldRecordTelemetry()", "readFieldNow(ic)", "observeField(sending)")) assertTrue(step, step in before)
        for (act in listOf("performEditorAction(", "sendKeyEvent(", "commitText(")) assertFalse(act, act in before)
    }

    @Test
    fun theSessionEndsWithWhatTheFieldShowedLast() {
        assertInOrder(
            "closeTelemetrySession", "readFieldNow(ic)?.let(::observeField)", "telemetrySessionOpen = false",
            "session.end(editMeter.mark)", "session.lastMessage", "trigger = \"session_close_unsent\"", "entry = entry,",
        )
        assertTrue("nothing of the text outlives the session", "enteredText = EnteredText(editMeter.mark)" in ServiceSource.function("closeTelemetrySession"))
    }
}
