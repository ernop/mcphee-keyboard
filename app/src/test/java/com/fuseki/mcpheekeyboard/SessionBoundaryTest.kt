package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A session is closed as the field it belongs to, and the next one opened as the new field. */
class SessionBoundaryTest {

    private val start = ServiceSource.function("onStartInput")
    private val close = start.indexOf("closeTelemetrySession(ic = null, closeReason = \"field_change\")")
    private val open = start.indexOf("openTelemetrySessionIfNeeded(openReason = \"field_start\")")

    /** Everything about the field that a session's rows are written from. */
    private val fieldState = listOf(
        "currentPackageName", "currentFieldId", "activeTrainerSpec", "currentProfile", "currentFieldPolicy",
        "currentFieldIsPassword", "currentFieldIsIncognito", "currentInputType", "currentFieldSawSensitivePaste",
        "lastSelectionStart", "lastSelectionEnd",
    )

    private fun assignment(name: String): IntRange =
        Regex("""(?m)^ +$name = """).findAll(start).single().range

    @Test
    fun theOldSessionClosesBeforeAnythingOfTheNewFieldIsTakenOver() {
        assertTrue(close > 0)
        for (name in fieldState) assertTrue("$name is already the new field's", close < assignment(name).first)
        assertTrue("messages change after the close", close < start.indexOf("startNewMessage()"))
    }

    @Test
    fun theNewSessionOpensOnceTheNewFieldIsTakenOver() {
        for (name in fieldState) assertTrue("$name is still the old field's", assignment(name).last < open)
    }

    @Test
    fun aSessionClosedByASettingsChangeKeepsTheBoardItWasTypedOn() {
        val closing = ServiceSource.function("closeTelemetrySession")
        assertTrue("prefs already hold the next board", "QwertyDesign()" !in closing && "prefsStore.qwertyDesign" !in closing)
        assertTrue("qwertyDesign = telemetrySessionDesign," in closing)
        assertTrue("telemetrySessionDesign = activeDesign.id" in ServiceSource.function("openTelemetrySessionIfNeeded"))
    }

    @Test
    fun aRestartOfTheSameFieldKeepsItsSession() {
        for (call in listOf(close, open)) {
            assertEquals("if (fieldChanged) {", start.substring(0, call).lines().last { it.trim().endsWith("{") }.trim())
        }
    }
}
