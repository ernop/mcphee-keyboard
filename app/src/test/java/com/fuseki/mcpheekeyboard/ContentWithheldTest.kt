package com.fuseki.mcpheekeyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.fuseki.mcpheekeyboard.mcphee.ContentWithheld
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which fields keep their content out of storage, learning and AI requests, and who asks. */
class ContentWithheldTest {

    private fun withheld(inputType: Int, imeOptions: Int = 0, unlocked: Boolean = true): ContentWithheld? {
        val info = EditorInfo().apply {
            this.inputType = inputType
            this.imeOptions = imeOptions
        }
        // The setting about apps' no-suggestions requests never changes what may be stored.
        val honored = FieldPolicy.fromEditorInfo(info, honorAppNoSuggestions = true, isUserUnlocked = unlocked)
        val ignored = FieldPolicy.fromEditorInfo(info, honorAppNoSuggestions = false, isUserUnlocked = unlocked)
        assertEquals(honored.contentWithheld, ignored.contentWithheld)
        return ignored.contentWithheld
    }

    @Test
    fun codeCardPhoneAndDateFieldsWithholdTheirContent() {
        for (type in listOf(
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME,
            InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME,
        )) {
            assertEquals("0x${type.toString(16)}", ContentWithheld.NUMBER, withheld(type))
        }
    }

    @Test
    fun passwordAndNoLearningFieldsWithholdTheirContentForTheirOwnReason() {
        val noLearning = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        for (type in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )) {
            assertEquals("0x${type.toString(16)}", ContentWithheld.PASSWORD, withheld(type))
            assertEquals(ContentWithheld.PASSWORD, withheld(type, noLearning, unlocked = false))
        }
        assertEquals(ContentWithheld.NO_LEARNING, withheld(InputType.TYPE_CLASS_TEXT, noLearning))
    }

    @Test
    fun ordinaryTextFieldsWithholdNothing() {
        for (type in listOf(
            InputType.TYPE_NULL,
            InputType.TYPE_CLASS_TEXT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        )) {
            assertEquals("0x${type.toString(16)}", null, withheld(type))
            assertEquals("0x${type.toString(16)}", null, withheld(type, EditorInfo.IME_ACTION_SEND))
        }
    }

    @Test
    fun beforeTheFirstUnlockEveryFieldWithholdsItsContent() {
        assertEquals(ContentWithheld.LOCKED, withheld(InputType.TYPE_CLASS_TEXT, unlocked = false))
        assertEquals(ContentWithheld.NUMBER, withheld(InputType.TYPE_CLASS_PHONE, unlocked = false))
        assertEquals(ContentWithheld.LOCKED, FieldPolicy.fromEditorInfo(null, isUserUnlocked = false).contentWithheld)
        assertEquals(null, FieldPolicy.fromEditorInfo(null).contentWithheld)
    }

    @Test
    fun theCodesAreTheOnesTheDatabaseColumnIsDefinedWith() {
        assertEquals(listOf("password", "number", "no_learning", "locked"), ContentWithheld.entries.map { it.code })
    }

    @Test
    fun everyPathThatTakesFieldTextOutOfTheFieldAsksThePolicyFirst() {
        val leaves = Regex(
            """LlmClient\.run\w*\(|ImageProviderClient\.generateImage\(|\w+Handoff\.setLaunchContext\(|saveRawTextAsPhrase\(repo, raw,|DictationWordPicker\(""",
        )
        val asks = Regex("""isContentWithheld\(\)|contentWithheldWhere\(\)""")
        val senders = ServiceSource.functions.filterValues { leaves.containsMatchIn(it) }
        assertEquals(
            setOf(
                "onRequestContextualSynonyms", "onAiRunAction", "onPngRunAiPrompt", "onPngOpenStudio",
                "onOpenFullScreenWriter", "onSaveFieldAsPhrase", "dictationWords",
            ),
            senders.keys,
        )
        for ((name, body) in senders) {
            val asked = asks.find(body)?.range?.first ?: Int.MAX_VALUE
            assertTrue("$name sends field text without asking the policy", asked < leaves.find(body)!!.range.first)
        }
        // Elsewhere only the PNG studio calls a provider, with the text the service handed it.
        val callers = ServiceSource.main.walkTopDown().filter { it.extension == "kt" }.filter {
            Regex("""LlmClient\.run\w*\(|ImageProviderClient\.generateImage\(""").containsMatchIn(it.readText())
        }.map { it.name }.toSet()
        assertEquals(setOf("KeyboardService.kt", "HandwritingOutputActivity.kt"), callers)
    }

    /** RecordingQueueTest: such a session takes no write but its own row. */
    @Test
    fun aWithheldFieldIsRecordedAsASessionThatSaysWhy() {
        val open = ServiceSource.function("openTelemetrySessionIfNeeded")
        assertTrue("contentWithheld = currentFieldPolicy.contentWithheld," in open)
        assertTrue("a private paste is not followed by another session", "currentFieldSawSensitivePaste) return" in open)
        val repository = ServiceSource.main.resolve("telemetry/TelemetryRepository.kt").readText()
        assertTrue("withheld = contentWithheld != null," in repository)
        assertTrue("contentWithheld = contentWithheld?.code," in repository)
    }

    @Test
    fun everythingElseIsRecordedOnlyWhereContentMayBeStored() {
        assertTrue("!isContentWithheld() &&" in ServiceSource.function("shouldRecordTelemetry"))
        val writes = Regex("""telemetryRepository\?\.(record|mark|resolve)\w+\(""")
        val asks = Regex("""shouldRecordTelemetry\(\)|recordTelem\b""")
        for ((name, body) in ServiceSource.functions) {
            val write = writes.find(body)?.range?.first ?: continue
            assertTrue("$name records without asking", (asks.find(body)?.range?.first ?: Int.MAX_VALUE) < write)
        }
    }

    /** What goes in by the keyboard is noted as it goes in, and every text read for storing is searched for what came another way. */
    @Test
    fun privateTextIsFoundBeforeTheTextOfAFieldIsStored() {
        fun functionsWith(part: String) = ServiceSource.functions.filterValues { part in it }.keys
        assertEquals(setOf("withholdFor", "pasteCurrent", "onPersonalSnippetClicked", "commitVoiceDictation"), functionsWith("withholdFor("))
        assertEquals(setOf("withholdFor", "noticePrivateText", "markSensitivePasteForCurrentField"), functionsWith("markSensitivePasteForCurrentField("))
        assertEquals(setOf("noticePrivateText", "observeField", "scheduleAnalyze", "setUndoRecord", "rememberWriterReturn",
            "captureWaypointIfNeeded", "captureDeleteWaypointIfNeeded", "capturePostEditWaypoint",
            "onEditCommand", "undoCurrent", "onBackspaceScrubStart", "checkVoicePrivacy"), functionsWith("noticePrivateText("))
        for ((function, parts) in mapOf(
            "observeField" to listOf("noticePrivateText(reading.text)\n", "if (!shouldRecordTelemetry()) return\n", "enteredText.observe(reading)"),
            "scheduleAnalyze" to listOf("readExtractedText(ic)", "noticePrivateText(text)\n", "shouldRecordTelemetry()", "recordMessageRevisionIfChanged("),
            "performEnter" to listOf("observeField(sending)\n", "val sentDraft = sending?.text?.takeIf { it.isNotBlank() && shouldRecordTelemetry() }\n", "performEditorAction("),
            "closeTelemetrySession" to listOf(
                "readFieldNow(ic)?.let(::observeField)\n", "if (!telemetrySessionOpen) return\n        val allowCapture = captureFinalText && shouldRecordTelemetry()\n",
                "val liveText = if (allowCapture) session.text else null\n",
            ),
        )) {
            val body = ServiceSource.function(function)
            val places = parts.map { part -> body.indexOf(part).also { assertTrue("$function has no $part", it >= 0) } }
            assertEquals(function, places.sorted(), places)
        }
        // No other read of the field is handed to the recording.
        assertEquals(setOf("observeField", "performEnter"), functionsWith("enteredText.observe(") + functionsWith("enteredText::observe"))
        assertEquals("only after a text that was no private one", 1, Regex("enteredText::observe").findAll(ServiceSource.function("performEnter")).count())
        assertTrue("val afterSend = if (enterApplied && sentDraft != null) readFieldNow(ic) else null\n" in ServiceSource.function("performEnter"))
    }

    @Test
    fun aPrivatePasteStopsEveryAiRequestStillRunning() {
        val body = ServiceSource.function("markSensitivePasteForCurrentField")
        for (job in listOf("aiJob", "wordChooserAiJob", "pngJob")) assertTrue(job, "$job?.cancel()" in body)
    }
}
