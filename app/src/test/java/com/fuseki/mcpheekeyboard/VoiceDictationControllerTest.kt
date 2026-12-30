package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.VoiceDictationTable
import com.fuseki.mcpheekeyboard.voice.DictationWords
import com.fuseki.mcpheekeyboard.voice.HeardPart
import com.fuseki.mcpheekeyboard.voice.HeardSpeech
import com.fuseki.mcpheekeyboard.voice.HeardStretch
import com.fuseki.mcpheekeyboard.voice.HeardWord
import com.fuseki.mcpheekeyboard.voice.PastDictation
import com.fuseki.mcpheekeyboard.voice.VoiceDictationController
import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceDraftOrigin
import com.fuseki.mcpheekeyboard.voice.VoiceDraftStore
import com.fuseki.mcpheekeyboard.voice.VoiceEnd
import com.fuseki.mcpheekeyboard.voice.VoiceEngineFactory
import com.fuseki.mcpheekeyboard.voice.VoiceError
import com.fuseki.mcpheekeyboard.voice.VoiceRecognizerAdapter
import com.fuseki.mcpheekeyboard.voice.VoiceRecognizerListener
import com.fuseki.mcpheekeyboard.voice.VoiceSegment
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import com.fuseki.mcpheekeyboard.voice.VoiceTextFormatter
import com.fuseki.mcpheekeyboard.voice.VoiceTiming
import com.fuseki.mcpheekeyboard.voice.WordSources
import com.fuseki.mcpheekeyboard.voice.heardSpeech
import com.fuseki.mcpheekeyboard.voice.toRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDictationControllerTest {

    /** Lines of the log that hold something the user said, or a word for the recognizer. The log leaves the phone in bug reports. */
    private val leaks = mutableListOf<String>()

    @After
    fun theLogHoldsNoneOfTheUsersWords() = assertEquals(emptyList<String>(), leaks)

    /** One recognizer pass, driven by the test through [listener]. */
    private inner class Mic(val listener: VoiceRecognizerListener, private val bench: Bench) : VoiceRecognizerAdapter {
        override val engine = "test_engine"
        var words: List<String>? = null
        var stopped = 0
        var canceled = 0
        var destroyed = 0
        override fun startListening(words: List<String>) {
            this.words = words
            bench.onStart(this)
        }
        override fun stopListening() {
            stopped++
            bench.stopError?.let { throw it }
        }
        override fun cancel() {
            canceled++
            listener.onError(VoiceError.CLIENT)
        }
        override fun destroy() {
            destroyed++
        }

        fun ready() = listener.onReadyForSpeech()
        fun speaks() = listener.onBeginningOfSpeech()
        fun silent() = listener.onEndOfSpeech()
        fun partial(words: String) {
            bench.keepOutOfTheLog(words)
            listener.onPartialText(words)
        }
        fun segment(words: String, vararg parts: HeardPart) = listener.onSegment(heard(words, parts))
        fun final(words: String?, vararg parts: HeardPart) = listener.onFinal(heard(words, parts))
        private fun heard(words: String?, parts: Array<out HeardPart>): HeardSpeech? {
            bench.keepOutOfTheLog(words.orEmpty())
            return heardSpeech(listOfNotNull(words), parts.asList(), stretches = null)
        }
        fun error(error: VoiceError, detail: String? = null) = listener.onError(error, detail)
    }

    /**
     * A controller with recorded callbacks and hand-moved clocks. Timers are recorded and never
     * removed, as when a timeout has already been dequeued.
     */
    private inner class Bench : VoiceEngineFactory, VoiceDictationController.Callback {
        var permission = true
        var apiKeyConfigured = true
        var available = true
        var withheld = false

        /** What had been said when the user's words were asked for. */
        val wordsAskedAfter = mutableListOf<String>()
        var created = 0
        var stopError: Throwable? = null
        var onStart: (Mic) -> Unit = {}
        val mics = mutableListOf<Mic>()
        val mic: Mic get() = mics.last()

        var wallMs = 1_000_000L
        var upMs = 70_000L
        fun pass(ms: Long) {
            wallMs += ms
            upMs += ms
        }

        val snapshots = mutableListOf<VoiceSessionSnapshot>()
        val inserted = mutableListOf<VoiceSessionSnapshot>()
        val insertedTexts: List<String> get() = inserted.map { it.draft.text }
        val ends = mutableListOf<Pair<VoiceEnd, String?>>()
        val ended = mutableListOf<VoiceSessionSnapshot>()
        val errors = mutableListOf<String>()
        val notices = mutableListOf<String>()
        val logs = mutableListOf<String>()
        private val ofTheUser = HashSet<String>()

        fun keepOutOfTheLog(words: String) {
            ofTheUser += words.lowercase().split(' ')
        }

        private fun log(line: String) {
            logs.add(line)
            val values = line.replace(Regex("""\w+="""), " ").lowercase().split(Regex("""[^\p{L}\p{N}_.']+"""))
            if (values.any { it.isNotEmpty() && it in ofTheUser }) leaks.add(line)
        }

        val timers = mutableListOf<Runnable>()
        var onChanged: (VoiceSessionSnapshot) -> Unit = {}
        var onUndo: (VoiceSessionSnapshot) -> Unit = {}
        var onInserted: (VoiceSessionSnapshot) -> Unit = {}
        var onEnded: (VoiceSessionSnapshot) -> Unit = {}

        override fun hasRecordAudioPermission() = permission
        override fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter? {
            if (!apiKeyConfigured) throw com.fuseki.mcpheekeyboard.voice.VoiceStartFailure(VoiceError.API_KEY_MISSING)
            created++
            return if (available) Mic(listener, this).also(mics::add) else null
        }

        override fun onVoiceSessionChanged(snapshot: VoiceSessionSnapshot) {
            snapshots.add(snapshot)
            onChanged(snapshot)
        }
        override fun onVoiceUndo(all: VoiceSessionSnapshot) = onUndo(all)
        override fun onVoiceFinalText(finished: VoiceSessionSnapshot) {
            inserted.add(finished)
            onInserted(finished)
        }
        override fun onVoiceEnded(ended: VoiceSessionSnapshot, how: VoiceEnd, errorCode: String?) {
            this.ended.add(ended)
            ends.add(how to errorCode)
            onEnded(ended)
        }
        override fun onVoiceError(errorCode: String, userMessage: String) {
            errors.add(errorCode)
            notices.add(userMessage)
        }

        val controller = VoiceDictationController(
            factory = this,
            callback = this,
            logInfo = ::log,
            logWarn = ::log,
            logError = ::log,
            scheduleDelay = { _, r -> timers.add(r) },
            cancelDelay = {},
            clockMs = { wallMs },
            elapsedMs = { upMs },
            isOrdinaryWord = { VoiceTextFormatter.isOrdinaryWord(it, TestLexiconAssets.dict2026Hunspell) },
            isContentWithheld = { withheld },
            dictationWords = { said ->
                wordsAskedAfter.add(said)
                val list = listOf("Zorbix", "Quasnir${wordsAskedAfter.size}")
                keepOutOfTheLog(list.joinToString(" "))
                DictationWords(list, WordSources(text = wordsAskedAfter.size, saved = 1))
            },
        )
        val now: VoiceSessionSnapshot get() = controller.snapshot()

        /** The deck was told of everything that it shows. Times and counts are for the recording only. */
        fun assertShown(message: String) = assertEquals(message, now.shown, snapshots.last().shown)
        private val VoiceSessionSnapshot.shown get() = copy(timing = null, listed = null)

        val state: VoiceSessionState get() = now.state
        val text: String get() = now.draft.text

        /** Starts a dictation the recognizer listens to, with [segments] already recognized. */
        fun listening(vararg segments: String): Bench {
            assertTrue(controller.start())
            mic.ready()
            segments.forEach { mic.segment(it) }
            return this
        }
    }

    // ---- Words the recognizer never finished ----

    @Test
    fun wordsShownButNeverFinishedStayMarkedHoweverThePassEnds() {
        val ways = mapOf<String, Bench.() -> Unit>(
            "network error while listening" to { mic.error(VoiceError.NETWORK) },
            "service lost while listening" to { mic.error(VoiceError.SERVER) },
            "silence while listening" to { mic.error(VoiceError.TIMEOUT) },
            "empty final while listening" to { mic.final("  ") },
            "session end while listening" to { mic.listener.onEndOfSegmentedSession() },
            "error while inserting" to { controller.stop(); mic.error(VoiceError.AUDIO) },
            "silence while inserting" to { controller.stop(); mic.error(VoiceError.NO_MATCH) },
            "empty final while inserting" to { controller.stop(); mic.final("") },
            "no answer while inserting" to { controller.stop(); mic.error(VoiceError.NETWORK_TIMEOUT) },
            "refused stop" to { stopError = IllegalStateException("binder dead"); controller.stop() },
            "silence while pausing" to { controller.pause(); mic.error(VoiceError.NO_MATCH) },
            "no answer while pausing" to { controller.pause(); mic.error(VoiceError.NETWORK_TIMEOUT) },
            "error while set aside" to { controller.setAside(); mic.error(VoiceError.CLIENT) },
            "keyboard destroyed" to { controller.destroy() },
        )
        for ((name, end) in ways) {
            for (earlier in listOf(emptyList(), listOf("First part."))) {
                val bench = Bench().listening(*earlier.toTypedArray())
                bench.mic.partial("and then some")
                bench.end()
                val tail = if (earlier.isEmpty()) "and then some" else "And then some"
                val expected = earlier.map { VoiceSegment(it) } + VoiceSegment(tail, confirmed = false)
                assertEquals("$name after $earlier", expected, bench.now.segments)
                assertEquals("$name: saved with its mark", bench.now.draft, bench.snapshots.last().persistableDraft)
                assertEquals("$name: marked words", 3, bench.now.draft.unconfirmedPlaces.size)
                assertTrue("$name: nothing inserted unasked", bench.inserted.isEmpty())
                assertTrue("$name: the deck stays", bench.ends.isEmpty())
            }
        }
    }

    /** The recognizer goes on, and its next words stand beside those that it never finished. */
    @Test
    fun anEmptyResultTakesNoWordsAway() {
        val bench = Bench().listening()
        bench.mic.partial("one two")
        for (empty in listOf("", " ", null)) bench.mic.listener.onPartialText(empty)
        assertEquals("one two", bench.now.currentPartial)
        bench.mic.segment("")
        assertEquals("one two" to VoiceSessionState.LISTENING, bench.text to bench.state)
        bench.mic.partial("three")
        bench.mic.segment("three")
        assertEquals("one two three" to listOf(0, 1), bench.text to bench.now.draft.unconfirmedPlaces)
    }

    @Test
    fun wordsThatGetTheirFinalResultAreConfirmedAndNotRepeated() {
        val ways = mapOf<String, Bench.() -> Unit>(
            "segment" to { mic.segment("hello there") },
            "final while listening" to { mic.final("hello there") },
            "final while pausing" to { controller.pause(); mic.final("hello there") },
            "segment, then the session end" to { controller.pause(); mic.segment("hello there"); mic.listener.onEndOfSegmentedSession() },
        )
        for ((name, end) in ways) {
            val bench = Bench().listening()
            bench.mic.partial("hello")
            bench.mic.partial("hello the")
            bench.end()
            assertEquals(name, listOf(VoiceSegment("hello there")), bench.now.segments)
            assertEquals(name, "", bench.now.currentPartial)
        }
    }

    @Test
    fun insertStopsOnceForAnUnconfirmedTailThatCanBeKeptOrDropped() {
        fun held(): Bench {
            val bench = Bench().listening("Meet at noon.")
            bench.mic.partial("bring the")
            bench.controller.stop()
            bench.mic.error(VoiceError.NO_MATCH)
            assertEquals(VoiceSessionState.INTERRUPTED, bench.state)
            assertEquals("VOICE_TAIL_UNCONFIRMED", bench.now.errorCode)
            assertEquals("a held insert is counted", listOf("VOICE_TAIL_UNCONFIRMED"), bench.errors)
            assertTrue(bench.inserted.isEmpty())
            return bench
        }

        val kept = held()
        kept.controller.stop()
        assertEquals(listOf("Meet at noon. Bring the"), kept.insertedTexts)
        assertEquals(2, kept.inserted.single().draft.unconfirmedPlaces.size)

        val dropped = held()
        assertTrue(dropped.controller.undoLastSegment())
        assertEquals("nothing on the deck is unconfirmed any more", VoiceSessionState.PAUSED to null, dropped.state to dropped.now.errorCode)
        assertNull(dropped.now.errorMessage)
        dropped.controller.stop()
        assertEquals(listOf("Meet at noon."), dropped.insertedTexts)

        // With every word confirmed, Insert goes through at once, also when silence ends the pass.
        val whole = Bench().listening("Meet at noon.")
        whole.controller.stop()
        whole.mic.error(VoiceError.TIMEOUT)
        assertEquals(listOf("Meet at noon."), whole.insertedTexts)
    }

    @Test
    fun droppingWordsClearsOnlyAMessageAboutThoseWords() {
        // Two unconfirmed stretches at the end: the message holds until both are gone.
        val two = Bench().listening("Meet at noon.")
        two.mic.partial("bring the")
        two.mic.error(VoiceError.NO_MATCH)
        two.timers.last().run()
        two.mic.ready()
        two.mic.partial("blue one")
        two.controller.stop()
        two.mic.error(VoiceError.NO_MATCH)
        two.controller.undoLastSegment()
        assertEquals(VoiceSessionState.INTERRUPTED to "VOICE_TAIL_UNCONFIRMED", two.state to two.now.errorCode)
        two.controller.undoLastSegment()
        assertEquals(VoiceSessionState.PAUSED to null, two.state to two.now.errorCode)
        assertEquals("Meet at noon.", two.text)

        // Why recognition stopped stays true whatever is dropped.
        val failed = Bench().listening("Meet at noon.")
        failed.mic.partial("bring the")
        failed.mic.error(VoiceError.NETWORK)
        failed.controller.undoLastSegment()
        assertEquals(VoiceSessionState.INTERRUPTED to "VOICE_NETWORK", failed.state to failed.now.errorCode)
        assertEquals("Meet at noon.", failed.text)
    }

    @Test
    fun insertDoesNotStopAgainForMarkedWordsTheUserAlreadySawAndSpokeOnFrom() {
        val bench = Bench().listening()
        bench.mic.partial("half heard")
        bench.mic.error(VoiceError.NO_MATCH)
        assertEquals(VoiceSessionState.REARMING, bench.state)
        bench.timers.last().run()
        bench.mic.ready()
        bench.controller.stop()
        bench.mic.final("and the rest")
        assertEquals(listOf("half heard and the rest"), bench.insertedTexts)
        assertEquals(2, bench.inserted.single().draft.unconfirmedPlaces.size)

        // From a still deck the marks are in view, so Insert takes the tail along.
        val paused = Bench().listening()
        paused.mic.partial("half heard")
        paused.controller.pause()
        paused.mic.final("")
        assertEquals(VoiceSessionState.PAUSED, paused.state)
        paused.controller.stop()
        assertEquals(listOf("half heard"), paused.insertedTexts)

        // Insert while the recognizer restarts after a silence has no more words to wait for.
        val rearming = Bench().listening("One.")
        rearming.mic.partial("two")
        rearming.mic.error(VoiceError.NO_MATCH)
        rearming.controller.stop()
        assertEquals("VOICE_TAIL_UNCONFIRMED", rearming.now.errorCode)
        assertTrue(rearming.inserted.isEmpty())
    }

    // ---- A deck without words ----

    private class Ending(
        val name: String,
        val how: VoiceEnd,
        val code: String? = null,
        val errors: List<String> = listOfNotNull(code),
        val act: Bench.() -> Unit,
    )

    @Test
    fun aDictationThatStopsWithoutWordsEnds() {
        val endings = listOf(
            Ending("paused before the recognizer was ready", VoiceEnd.NO_WORDS) { controller.start(); controller.pause(); mic.final(null) },
            Ending("paused, silence", VoiceEnd.NO_WORDS) { listening(); controller.pause(); mic.error(VoiceError.NO_MATCH) },
            Ending("paused while the recognizer restarts", VoiceEnd.NO_WORDS) { listening(); mic.final(null); controller.pause() },
            Ending("typing before the recognizer was ready", VoiceEnd.NO_WORDS) { controller.start(); controller.setAside(); mic.final(null) },
            Ending("typing, empty final", VoiceEnd.NO_WORDS) { listening(); controller.setAside(); mic.final("") },
            Ending("typing, no answer", VoiceEnd.ERROR, VoiceError.NETWORK_TIMEOUT.code) { listening(); controller.setAside(); mic.error(VoiceError.NETWORK_TIMEOUT) },
            Ending("typing, recognizer error", VoiceEnd.ERROR, "VOICE_CLIENT") {
                listening(); controller.setAside(); mic.error(VoiceError.CLIENT)
            },
            Ending("error while listening", VoiceEnd.ERROR, "VOICE_NETWORK") { listening(); mic.error(VoiceError.NETWORK) },
            Ending("insert, silence", VoiceEnd.ERROR, "VOICE_NO_MATCH") { listening(); controller.stop(); mic.error(VoiceError.NO_MATCH) },
            Ending("keyboard destroyed", VoiceEnd.NO_WORDS) { listening(); controller.destroy() },
            Ending("undo of the only words, paused", VoiceEnd.CANCELED) {
                listening("one"); controller.pause(); mic.final(""); controller.undoLastSegment()
            },
            Ending("undo of the only words, after an error", VoiceEnd.CANCELED, errors = listOf("VOICE_SERVER")) {
                listening("one"); mic.error(VoiceError.SERVER); controller.undoLastSegment()
            },
        )
        for (ending in endings) {
            val bench = Bench().also(ending.act)
            assertEquals(ending.name, VoiceSessionState.IDLE, bench.state)
            assertFalse(ending.name, bench.now.hasAnyText)
            assertEquals(ending.name, listOf(ending.how to ending.code), bench.ends)
            assertEquals(ending.name, ending.errors, bench.errors)
            assertTrue(ending.name, bench.inserted.isEmpty())
        }
    }

    @Test
    fun aDeckThatHoldsWordsOrStillListensStays() {
        // Nothing heard yet, but the microphone is open or about to reopen.
        val silent = Bench().listening()
        assertEquals(VoiceSessionState.LISTENING, silent.state)
        silent.mic.error(VoiceError.TIMEOUT)
        assertEquals(VoiceSessionState.REARMING, silent.state)

        // Undo of the only words goes on listening for others.
        val again = Bench().listening("one")
        assertTrue(again.controller.undoLastSegment())
        assertEquals(VoiceSessionState.LISTENING, again.state)
        assertFalse(again.controller.undoLastSegment())

        // Undo while last words may still arrive waits for them.
        val finishing = Bench().listening("one")
        finishing.controller.pause()
        finishing.controller.undoLastSegment()
        finishing.mic.final("two")
        assertEquals("two", finishing.text)

        for (stop in listOf<Bench.() -> Unit>({ controller.pause() }, { controller.setAside() })) {
            val bench = Bench().listening("one")
            bench.stop()
            bench.mic.final("")
            assertEquals(VoiceSessionState.PAUSED, bench.state)
            assertEquals("one", bench.text)
            assertTrue(bench.ends.isEmpty())
        }
    }

    // ---- Set aside, brought back, shown again ----

    @Test
    fun aDraftSetAsideByTypingWaitsUntilItIsBroughtBack() {
        val bench = Bench().listening("one two")
        bench.mic.partial("three")
        bench.controller.setAside()
        assertEquals("the last words are asked for, not cut off", 1 to 0, bench.mic.stopped to bench.mic.canceled)
        assertTrue(bench.now.setAside && bench.now.targetChanged)
        bench.mic.final("three four")
        assertEquals(VoiceSessionState.PAUSED, bench.state)
        assertTrue(bench.now.setAside)
        assertEquals("one two three four", bench.text)

        // Every further key asks again: nothing changes, so nothing is saved or drawn again.
        val before = bench.snapshots.size
        repeat(3) { bench.controller.setAside() }
        assertEquals(before, bench.snapshots.size)

        bench.controller.bringBack()
        assertFalse(bench.now.setAside)
        assertTrue("it still goes in only through Insert here", bench.now.targetChanged)
        assertEquals(VoiceSessionState.PAUSED, bench.state)

        // Speaking on brings it back as well.
        bench.controller.setAside()
        assertTrue(bench.controller.resume())
        assertFalse(bench.now.setAside)
        assertTrue(bench.now.targetChanged)
    }

    @Test
    fun aFieldChangeWhileInsertingPausesWithTheLastWords() {
        val bench = Bench().listening("start")
        bench.controller.stop()
        bench.controller.setAside()
        assertEquals(0, bench.mic.canceled)
        bench.mic.final("end")
        assertEquals(VoiceSessionState.PAUSED, bench.state)
        assertTrue(bench.now.targetChanged)
        assertEquals("start end", bench.text)
        assertTrue("Nothing reaches the new field without Insert here", bench.inserted.isEmpty())

        // Insert here, tapped while the words of a set-aside draft are still coming, waits for them;
        // a key after that tap sets the draft aside once more.
        for (keyAfterInsert in listOf(false, true)) {
            val late = Bench().listening("start")
            late.controller.setAside()
            late.controller.stop()
            if (keyAfterInsert) late.controller.setAside()
            late.mic.final("end")
            assertEquals(if (keyAfterInsert) emptyList() else listOf("start end"), late.insertedTexts)
        }
    }

    @Test
    fun aDraftIsShownPausedWithoutTheMicrophone() {
        val bench = Bench()
        val words = listOf(VoiceSegment("words from"), VoiceSegment("before", confirmed = false))
        assertTrue(bench.controller.showRecovered(VoiceDraft("words from before", listOf(11..16))))
        assertEquals(VoiceSessionState.PAUSED, bench.state)
        assertEquals(VoiceDraftOrigin.RECOVERED, bench.now.origin)
        assertTrue(bench.now.targetChanged)
        assertFalse(bench.now.setAside)
        assertEquals(words, bench.now.segments)
        assertNull("nobody knows how long it took", bench.now.timing)
        assertTrue(bench.mics.isEmpty())

        // Words on the deck are never replaced.
        assertFalse(bench.controller.showPast(past("other")))
        assertFalse(bench.controller.start())
        assertEquals(words, bench.now.segments)

        // Speaking on makes it an ordinary dictation, of a length still unknown.
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.mic.segment("and after")
        assertEquals(VoiceDraftOrigin.DICTATED, bench.now.origin)
        assertNull(bench.now.timing)

        bench.controller.cancel()
        assertTrue(bench.controller.start())
        assertTrue(bench.now.segments.isEmpty())
        assertEquals(VoiceDraftOrigin.DICTATED, bench.now.origin)
    }

    @Test
    fun aDictationInWhichNothingWasSaidGivesWayToTheLastOne() {
        val bench = Bench().listening()
        assertFalse("there is none", bench.controller.showPast(emptyList()))
        assertEquals(VoiceSessionState.LISTENING, bench.state)
        assertTrue(bench.controller.showPast(past("said before")))
        assertEquals(1, bench.mic.canceled)
        assertEquals(listOf(VoiceEnd.NO_WORDS to null), bench.ends)
        assertEquals("said before", bench.text)
        // The recognizer that was closed for it can no longer add words.
        bench.mic.partial("late")
        bench.mic.final("late")
        assertEquals("said before", bench.text)

        // One word on its way is enough to keep the dictation.
        val speaking = Bench().listening()
        speaking.mic.partial("new")
        assertFalse(speaking.controller.showPast(past("said before")))
        assertEquals(VoiceSessionState.LISTENING, speaking.state)
    }

    @Test
    fun aDictationSetAsideBeforeAnyWordGivesWayToANewOne() {
        val bench = Bench().listening()
        bench.controller.setAside()
        val old = bench.mic
        assertTrue(bench.controller.start())
        assertEquals(listOf(VoiceEnd.NO_WORDS to null), bench.ends)
        old.final("late")
        assertEquals(VoiceSessionState.STARTING, bench.state)
        assertFalse(bench.now.setAside || bench.now.targetChanged || bench.now.hasAnyText)

        // One with words, or on an open deck, is never replaced.
        val keeps = listOf<Bench.() -> Unit>(
            { listening("one"); controller.setAside() },
            { listening(); mic.partial("on"); controller.setAside() },
            { listening() },
            { listening(); controller.pause() },
        )
        for (keep in keeps) {
            val kept = Bench().also(keep)
            val before = kept.now
            assertFalse(kept.controller.start())
            assertEquals(before, kept.now)
            assertTrue(kept.ends.isEmpty())
        }
    }

    // ---- Listening, pausing, inserting ----

    @Test
    fun aSessionStitchesSegmentsRearmsOnSilenceAndInsertsOnlyWhenAsked() {
        val bench = Bench().listening("First sentence.", "very very good")
        val sid = bench.controller.activeSessionId
        assertEquals("First sentence. Very very good", bench.text)

        // A long silence restarts the recognizer instead of ending the session.
        bench.mic.error(VoiceError.TIMEOUT)
        assertEquals(VoiceSessionState.REARMING, bench.state)
        bench.timers.removeLast().run()
        assertEquals(2, bench.mics.size)
        bench.mic.ready()
        bench.mic.final("third part")
        assertEquals(VoiceSessionState.REARMING, bench.state)
        assertEquals(3, bench.now.segments.size)

        assertTrue(bench.controller.undoLastSegment())
        assertEquals(listOf("First sentence.", "Very very good"), bench.now.segments.map { it.text })

        bench.controller.pause()
        assertEquals(VoiceSessionState.PAUSED, bench.state)
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        assertTrue(bench.inserted.isEmpty())
        bench.controller.stop()
        bench.mic.final("final thought.")
        assertEquals(listOf("First sentence. Very very good final thought."), bench.insertedTexts)
        assertEquals(sid, bench.inserted.single().sessionId)
        assertEquals(VoiceSessionState.IDLE, bench.state)
        assertTrue(bench.errors.isEmpty() && bench.ends.isEmpty())
    }

    @Test
    fun aSentenceThatGoesOnAfterAPauseKeepsOnlyItsOwnCapitals() {
        // The recognizer starts every segment with a capital, whatever came before the pause.
        val text = { segments: Array<String> -> Bench().listening(*segments).text }
        assertEquals("We walked to the store and bought milk.", text(arrayOf("We walked to", "The store", "And bought milk.")))
        assertEquals("First, then we left.", text(arrayOf("First,", "Then we left.")))
        assertEquals("We met Anna in Paris and I left.", text(arrayOf("We met", "Anna in", "Paris and", "I left.")))
        // After a sentence end the next segment starts a new one, with or without the recognizer's capital.
        assertEquals("We left. Then it rained. And stopped.", text(arrayOf("We left.", "Then it rained.", "and stopped.")))

        // Also for words that never got their final result, whose marks still cover just them.
        val cut = Bench().listening("We walked to")
        cut.mic.partial("The store")
        cut.controller.pause()
        cut.mic.error(VoiceError.NO_MATCH)
        assertEquals("We walked to the store", cut.text)
        assertEquals(listOf("the store"), cut.now.draft.unconfirmed.map { cut.text.substring(it) })

        // Speaking on from words shown again goes on in their sentence.
        val again = Bench()
        assertTrue(again.controller.showRecovered(VoiceDraft("We walked to")))
        assertTrue(again.controller.resume())
        again.mic.ready()
        again.mic.segment("The store")
        assertEquals("We walked to the store", again.text)

        // The first word waits for Insert, which knows the text before the cursor.
        assertEquals("Then we left", text(arrayOf("Then we left")))
        assertEquals("then we left", text(arrayOf("then we left")))
    }

    @Test
    fun insertBeforeAnythingIsShownAsksForTheWordsInsteadOfCanceling() {
        val bench = Bench()
        assertTrue(bench.controller.start())
        bench.controller.stop()
        assertEquals(1 to 0, bench.mic.stopped to bench.mic.canceled)
        assertTrue(bench.controller.isListening)
        bench.mic.final("quick phrase")
        assertEquals(listOf("quick phrase"), bench.insertedTexts)
        assertFalse(bench.controller.isListening)
    }

    @Test
    fun pauseAndInsertDrainOpeningAudioEvenOnARollover() {
        val bench = Bench()
        bench.controller.start()
        bench.controller.pause()
        assertEquals(1, bench.mic.stopped)
        bench.mic.final("one")
        assertEquals(VoiceSessionState.PAUSED, bench.state)
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.mic.listener.onEndOfSegmentedSession()
        bench.timers.last().run()
        bench.controller.stop()
        assertEquals(1, bench.mic.stopped)
        bench.mic.final("two")
        assertEquals(listOf("one two"), bench.insertedTexts)
    }

    @Test
    fun aSecondTapWhileFinalizingWaitsForTheSameLastWords() {
        for (firstTap in listOf<Bench.() -> Unit>({ controller.stop() }, { controller.pause() })) {
            val bench = Bench().listening("one")
            bench.mic.partial("tw")
            bench.firstTap()
            bench.controller.stop()
            assertEquals(VoiceSessionState.FINISHING, bench.state)
            assertEquals(1 to 0, bench.mic.stopped to bench.mic.canceled)
            assertTrue(bench.inserted.isEmpty())
            bench.mic.final("two")
            assertEquals(listOf("one two"), bench.insertedTexts)
        }
    }

    @Test
    fun aTimeoutKeepsTheDraftUnsentAndAStaleOneDoesNothing() {
        val bench = Bench().listening("one")
        val sid = bench.controller.activeSessionId
        bench.controller.stop()
        val firstPass = bench.mic
        bench.controller.pause()
        bench.mic.final("two")
        assertEquals(VoiceSessionState.PAUSED, bench.state)
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.controller.stop()
        assertEquals(sid, bench.controller.activeSessionId)
        firstPass.error(VoiceError.NETWORK_TIMEOUT)
        assertEquals(VoiceSessionState.FINISHING, bench.state)

        bench.mic.error(VoiceError.NETWORK_TIMEOUT)
        assertTrue("Nothing is inserted without the last words", bench.inserted.isEmpty())
        assertEquals(VoiceSessionState.INTERRUPTED, bench.state)
        assertEquals(VoiceError.NETWORK_TIMEOUT.code, bench.now.errorCode)
        assertEquals(listOf(VoiceError.NETWORK_TIMEOUT.code), bench.errors)
        assertEquals("one two", bench.text)
        bench.controller.stop()
        assertEquals(listOf("one two"), bench.insertedTexts)
        bench.timers.forEach(Runnable::run)
        assertEquals(VoiceSessionState.IDLE, bench.state)
        assertEquals(1, bench.inserted.size)

        // The one that would open the microphone again, after the user paused or closed the deck in the meantime.
        for (close in listOf<Bench.() -> Unit>({ controller.pause() }, { controller.cancel() }, { controller.stop() }, { controller.setAside() })) {
            val closed = Bench().listening("one")
            closed.mic.final(null)
            closed.close()
            val then = closed.now
            closed.timers.single().run()
            assertEquals(1 to then, closed.mics.size to closed.now)
        }
    }

    @Test
    fun nothingHappensToADeckThatIsClosed() {
        val bench = Bench()
        val taps = listOf<Bench.() -> Unit>(
            { controller.setAside() }, { controller.bringBack() }, { controller.pause() }, { controller.stop() }, { controller.cancel() },
            { controller.destroy() }, { assertFalse(controller.undoLastSegment()) }, { assertFalse(controller.resume()) },
        )
        for (tap in taps) bench.tap()
        assertTrue(bench.snapshots.isEmpty() && bench.ends.isEmpty() && bench.inserted.isEmpty() && bench.errors.isEmpty())
        bench.listening("one")
        assertFalse(bench.now.setAside || bench.now.targetChanged || bench.now.withheld)
        assertFalse("it listens already", bench.controller.resume())
        assertEquals(1, bench.mics.size)
    }

    @Test
    fun theNextDictationTakesNothingOverFromTheOneBefore() {
        val bench = Bench().listening()
        assertTrue(bench.controller.showPast(past("one", "two")))
        assertTrue(bench.controller.resume())
        repeat(2) {
            bench.mic.ready()
            bench.mic.final(null)
            bench.timers.last().run()
        }
        bench.controller.cancel()
        assertEquals(2, bench.ended.last().restartCount)
        assertTrue(bench.controller.start())
        assertEquals(0, bench.now.restartCount)
        bench.controller.cancel()

        assertTrue(bench.controller.showPast(past("one", "two")))
        bench.controller.stop()
        bench.listening("three")
        assertTrue(bench.controller.undoLastSegment())
        assertEquals("none of the past ones takes its place", VoiceSessionState.LISTENING to "", bench.state to bench.text)
    }

    @Test
    fun anErrorBeforeListeningKeepsTheWordsWithoutARestartLoop() {
        val bench = Bench().listening()
        bench.mic.final("kept text")
        bench.timers.removeLast().run()
        bench.mic.error(VoiceError.TIMEOUT)
        assertEquals(VoiceSessionState.INTERRUPTED, bench.state)
        assertTrue("a recognizer that never listened is not restarted", bench.timers.isEmpty())
        assertEquals("kept text", bench.text)
        assertEquals(VoiceError.TIMEOUT.userMessage, bench.now.errorMessage)
        bench.controller.stop()
        assertEquals(listOf("kept text"), bench.insertedTexts)

        // Nor is one that ends every pass at once, without listening and without words.
        val ends = listOf<Bench.() -> Unit>({ mic.final(null) }, { mic.listener.onEndOfSegmentedSession() })
        for (end in ends) {
            val idle = Bench()
            assertTrue(idle.controller.start())
            idle.end()
            assertTrue(idle.timers.isEmpty())
            assertEquals(listOf(VoiceEnd.ERROR to "VOICE_NO_MATCH"), idle.ends)

            val later = Bench().listening("kept text")
            later.mic.final(null)
            later.timers.removeLast().run()
            later.end()
            assertTrue(later.timers.isEmpty())
            assertEquals(VoiceSessionState.INTERRUPTED to "kept text", later.state to later.text)
        }

        // Words prove that it listened, also when it never said so.
        val quiet = Bench()
        assertTrue(quiet.controller.start())
        quiet.mic.final("one")
        assertEquals(VoiceSessionState.REARMING, quiet.state)
        quiet.timers.last().run()
        quiet.mic.final("two")
        assertEquals(VoiceSessionState.REARMING to "one two", quiet.state to quiet.text)
        for (words in listOf<Bench.() -> Unit>({ mic.partial("one") }, { mic.segment("one") })) {
            val going = Bench()
            assertTrue(going.controller.start())
            going.words()
            assertEquals(VoiceSessionState.LISTENING, going.state)
            going.mic.error(VoiceError.TIMEOUT)
            assertEquals(VoiceSessionState.REARMING, going.state)
        }
    }

    @Test
    fun lateCallbacksOfAnEarlierRecognizerAreIgnored() {
        val bench = Bench().listening()
        val old = bench.mic
        bench.controller.cancel()
        assertEquals("cancel ends silently, though the recognizer answers it with an error", emptyList<String>(), bench.errors)
        assertEquals(listOf(VoiceEnd.CANCELED to null), bench.ends)
        assertTrue(bench.controller.start())
        val before = bench.now
        old.ready()
        old.speaks()
        old.partial("stale partial")
        old.segment("stale segment")
        old.silent()
        old.final("stale final")
        old.error(VoiceError.SERVER)
        assertEquals("the new one does not listen yet", VoiceSessionState.STARTING, bench.state)
        assertEquals(before, bench.now)
        bench.mic.ready()
        bench.controller.stop()
        bench.mic.final("fresh final")
        assertEquals(listOf("fresh final"), bench.insertedTexts)
        assertTrue(bench.errors.isEmpty())
    }

    @Test
    fun aRecognizerThatCannotRunIsReportedOnce() {
        val throwing = Bench().apply { onStart = { throw IllegalStateException("binder dead") } }
        assertFalse(throwing.controller.start())
        assertEquals(listOf("VOICE_START_FAILED"), throwing.errors)

        // It reports an error and then throws from the same call: one failure, not two.
        val both = Bench().apply {
            onStart = {
                it.error(VoiceError.SERVER)
                throw IllegalStateException("after its own error")
            }
        }
        assertFalse(both.controller.start())
        assertEquals(listOf("VOICE_SERVER"), both.errors)
        assertEquals(listOf(VoiceEnd.ERROR to "VOICE_SERVER"), both.ends)

        val refusing = Bench().listening("words").apply { stopError = IllegalStateException("binder dead") }
        refusing.controller.stop()
        assertEquals(listOf("VOICE_STOP_FAILED"), refusing.errors)
        assertEquals("words", refusing.text)
        assertTrue(refusing.logs.any { "VOICE_STOP_FAILED err=IllegalStateException" in it })

        val denied = Bench().apply { permission = false }
        assertFalse(denied.controller.start())
        assertEquals(listOf("VOICE_PERMISSION"), denied.errors)
        assertTrue("no dictation began", denied.ends.isEmpty() && denied.snapshots.isEmpty())

        // Permission withdrawn during a pause: the words stay.
        val withdrawn = Bench().listening("words")
        withdrawn.controller.pause()
        withdrawn.mic.final("")
        withdrawn.permission = false
        assertFalse(withdrawn.controller.resume())
        assertEquals(VoiceSessionState.INTERRUPTED, withdrawn.state)
        assertEquals("words", withdrawn.text)
    }

    // ---- The phone's own recognizer and the user's words ----

    @Test
    fun withoutARecognizerOfThePhonesOwnANoticeSaysSoAndNoOtherIsOpened() {
        val bench = Bench().apply { available = false }
        assertFalse(bench.controller.start())
        assertEquals(listOf("VOICE_SERVICE_UNAVAILABLE"), bench.errors)
        assertEquals(listOf("Voice transcription service unavailable"), bench.notices)
        assertEquals("asked for once", 1 to 0, bench.created to bench.mics.size)
        assertEquals(listOf(VoiceEnd.ERROR to "VOICE_SERVICE_UNAVAILABLE"), bench.ends)
        assertEquals(VoiceSessionState.IDLE, bench.state)

        // Gone while the user speaks: the words stay on the deck.
        val gone = Bench().listening("one")
        gone.mic.listener.onEndOfSegmentedSession()
        gone.available = false
        gone.timers.last().run()
        assertEquals(VoiceSessionState.INTERRUPTED to "one", gone.state to gone.text)
        assertEquals(listOf("VOICE_SERVICE_UNAVAILABLE"), gone.errors)
    }

    @Test
    fun eachRecognizerGetsTheWordsAsTheyAreWhenItOpens() {
        val bench = Bench().listening("one", "two")
        assertEquals(listOf("Zorbix", "Quasnir1"), bench.mic.words)
        bench.mic.partial("three")
        bench.mic.error(VoiceError.TIMEOUT)
        bench.timers.last().run()
        assertEquals(listOf("Zorbix", "Quasnir2"), bench.mic.words)
        bench.mic.ready()
        bench.controller.pause()
        bench.mic.final("four")
        assertTrue(bench.controller.resume())
        assertEquals(listOf("Zorbix", "Quasnir3"), bench.mic.words)
        assertEquals(listOf("", "one two three", "one two three four"), bench.wordsAskedAfter)
    }

    @Test
    fun missingApiKeyFailsCleanlyAndKeepsExistingWordsOnDeck() {
        val fresh = Bench().apply { apiKeyConfigured = false }
        assertFalse(fresh.controller.start())
        assertEquals(listOf(VoiceError.API_KEY_MISSING.code), fresh.errors)
        assertEquals(VoiceSessionState.IDLE, fresh.state)
        assertEquals(0, fresh.created)

        // Key removed before a rearm: words already spoken stay on the deck.
        val active = Bench().listening("one")
        active.mic.listener.onEndOfSegmentedSession()
        active.apiKeyConfigured = false
        active.timers.last().run()
        assertEquals(VoiceSessionState.INTERRUPTED to "one", active.state to active.text)
        assertEquals(listOf(VoiceError.API_KEY_MISSING.code), active.errors)
    }

    @Test
    fun wordsSaidIntoAWithheldFieldAreNotAmongThem() {
        val bench = Bench().apply { withheld = true }.listening("forty two eleven")
        bench.controller.pause()
        bench.mic.final("")
        bench.withheld = false
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.mic.segment("and one more")
        bench.mic.listener.onEndOfSegmentedSession()
        bench.timers.last().run()
        assertEquals(listOf("", "", "and one more"), bench.wordsAskedAfter)
    }

    // ---- One session that goes on through pauses, with its text in segments ----

    @Test
    fun aSessionInSegmentsGoesOnThroughPausesUntilInsert() {
        val bench = Bench().listening()
        for (words in listOf("We met Anna.", "It rained.")) {
            bench.mic.partial(words.dropLast(3))
            bench.pass(12_000)
            bench.mic.segment(words)
            assertEquals("the microphone stays open", VoiceSessionState.LISTENING, bench.state)
        }
        bench.mic.partial("Then we")
        bench.controller.stop()
        bench.mic.partial("Then we left")
        bench.mic.segment("Then we left.")
        assertTrue("the session has not ended yet", bench.inserted.isEmpty())
        bench.mic.listener.onEndOfSegmentedSession()
        assertEquals(listOf("We met Anna. It rained. Then we left."), bench.insertedTexts)
        assertEquals(0, bench.inserted.single().draft.unconfirmedPlaces.size)
        assertEquals("one recognizer for the whole dictation", 1 to 0, bench.mics.size to bench.inserted.single().restartCount)

        // Whatever the recognizer still says is not said twice.
        bench.mic.segment("Then we left.")
        bench.mic.listener.onEndOfSegmentedSession()
        assertEquals(1, bench.inserted.size)
        assertEquals(VoiceSessionState.IDLE to false, bench.state to bench.now.hasAnyText)
    }

    @Test
    fun aSessionThatEndsWhileTheUserGoesOnIsFollowedByAnother() {
        val bench = Bench().listening("One.")
        bench.mic.listener.onEndOfSegmentedSession()
        assertEquals("the microphone is closed", VoiceSessionState.REARMING, bench.state)
        bench.timers.last().run()
        assertEquals(VoiceSessionState.REARMING, bench.state)
        bench.mic.ready()
        assertEquals(VoiceSessionState.LISTENING, bench.state)
        bench.mic.partial("two")
        bench.mic.segment("Two.")
        bench.controller.pause()
        bench.mic.listener.onEndOfSegmentedSession()
        assertEquals(VoiceSessionState.PAUSED to "One. Two.", bench.state to bench.text)
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.controller.stop()
        bench.mic.segment("Three.")
        bench.mic.listener.onEndOfSegmentedSession()
        assertEquals(listOf("One. Two. Three."), bench.insertedTexts)
    }

    @Test
    fun undoTakesBackTheWordsStillBeingRecognizedBeforeTheFinishedOnes() {
        val bench = Bench().listening("First part.")
        bench.mic.partial("and then sum")
        val old = bench.mic
        assertTrue(bench.controller.undoLastSegment())
        assertEquals("First part.", bench.text)
        assertEquals("", bench.now.currentPartial)
        // The recognizer still has those words, so it begins anew, and what it makes of them does not come back.
        assertEquals(VoiceSessionState.REARMING, bench.state)
        old.segment("And then sum.")
        old.listener.onEndOfSegmentedSession()
        bench.timers.last().run()
        bench.mic.ready()
        bench.mic.segment("And then some.")
        assertEquals("First part. And then some.", bench.text)
        assertTrue(bench.controller.undoLastSegment())
        assertEquals("no words on their way: the finished ones", "First part.", bench.text)
        assertEquals(VoiceSessionState.LISTENING, bench.state)

        // Also when they are the only ones: dictation goes on.
        val only = Bench().listening()
        only.mic.partial("wrong")
        assertTrue(only.controller.undoLastSegment())
        assertEquals(VoiceSessionState.REARMING to false, only.state to only.now.hasAnyText)
        assertTrue(only.ends.isEmpty())
    }

    @Test
    fun undoWhileTheLastWordsAreFinishedLeavesTheRestToInsertOrPause() {
        fun finishing(vararg finished: String, how: Bench.() -> Unit) = Bench().listening(*finished).apply {
            mic.partial("and then sum")
            how()
            assertTrue(controller.undoLastSegment())
            mic.segment("And then sum.")
            mic.listener.onEndOfSegmentedSession()
        }
        assertEquals(listOf("First part."), finishing("First part.") { controller.stop() }.insertedTexts)
        val paused = finishing("First part.") { controller.pause() }
        assertEquals(VoiceSessionState.PAUSED to "First part.", paused.state to paused.text)
        for (how in listOf<Bench.() -> Unit>({ controller.stop() }, { controller.pause() })) {
            val nothing = finishing(how = how)
            assertEquals(listOf(VoiceEnd.CANCELED to null), nothing.ends)
            assertTrue(nothing.inserted.isEmpty() && nothing.errors.isEmpty())
        }
    }

    /**
     * Speaks numbered words with pauses, Undo, Pause and Resume in any order, to a recognizer that goes on through
     * pauses and to one that ends at each. Every word said into the open microphone goes in once, in its place,
     * unless Undo took it back.
     */
    @Test
    fun noWordIsLostOrRepeatedWhateverTheUserDoesWhileSpeaking() {
        for (goesOn in listOf(true, false)) for (seed in 0 until 300) {
            val rnd = java.util.Random(seed.toLong())
            val bench = Bench().listening()
            val pieces = ArrayList<String>()
            val saying = ArrayList<String>()
            var count = 0
            fun reopen() {
                if (bench.state == VoiceSessionState.REARMING) bench.timers.last().run()
                bench.mic.ready()
            }
            /** What the recognizer answers to silence, or at the end of the session. */
            fun finish(session: Boolean) {
                val words = saying.joinToString(" ")
                saying.clear()
                if (words.isNotEmpty()) pieces.add(words)
                if (!goesOn) {
                    bench.mic.final(words)
                } else {
                    if (words.isNotEmpty()) bench.mic.segment(words)
                    if (session) bench.mic.listener.onEndOfSegmentedSession()
                }
            }
            repeat(40) {
                when (rnd.nextInt(10)) {
                    in 0..5 -> {
                        saying.add("w${++count}")
                        bench.mic.partial(saying.joinToString(" "))
                    }
                    6, 7 -> { finish(session = rnd.nextInt(4) == 0); reopen() }
                    8 -> if (bench.now.hasAnyText) {
                        if (saying.isNotEmpty()) saying.clear() else pieces.removeAt(pieces.lastIndex)
                        assertTrue(bench.controller.undoLastSegment())
                        reopen()
                    }
                    else -> if (bench.now.hasAnyText) {
                        bench.controller.pause()
                        finish(session = true)
                        assertTrue(bench.controller.resume())
                        bench.mic.ready()
                    }
                }
                bench.assertShown("seed $seed goes on $goesOn")
                val shown = (pieces + saying.joinToString(" ")).filter { it.isNotEmpty() }.joinToString(" ")
                assertEquals("seed $seed goes on $goesOn", shown, "${bench.text} ${bench.now.currentPartial}".trim())
            }
            saying.add("end")
            bench.mic.partial(saying.joinToString(" "))
            bench.controller.stop()
            finish(session = true)
            assertEquals("seed $seed goes on $goesOn", listOf(pieces.joinToString(" ")), bench.insertedTexts)
        }
    }

    // ---- What is saved ----

    @Test
    fun theSavedDraftIsWhatTheDeckHoldsAndIsCompleteBeforeInsert() {
        val bench = Bench()
        val saved = { bench.snapshots.last().persistableDraft }
        assertTrue(bench.controller.start())
        assertNull(saved())
        bench.mic.ready()
        bench.mic.partial("not final")
        assertNull(saved())
        bench.mic.segment("only segment")
        assertEquals(VoiceDraft("only segment"), saved())
        bench.controller.undoLastSegment()
        assertNull(saved())
        bench.mic.segment("one")
        bench.controller.stop()
        bench.mic.final("two")
        // The whole transcript in an active snapshot, then the ended session, which saves nothing.
        assertEquals(listOf(VoiceDraft("one two"), null), bench.snapshots.takeLast(2).map { it.persistableDraft })
        assertEquals(VoiceDraft("one two"), bench.inserted.single().draft)
    }

    @Test
    fun theLastDictationShownAgainIsNotAnUnsentDraft() {
        val bench = Bench()
        val saved = { bench.snapshots.last().persistableDraft }
        assertTrue(bench.controller.showPast(past("sent before")))
        assertNull("a restart would bring it back as if it had never been inserted", saved())
        // Speaking on makes one unsent dictation of the old words and the new.
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.mic.segment("and more")
        assertEquals(VoiceDraft("sent before and more"), saved())

        val recovered = Bench()
        assertTrue(recovered.controller.showRecovered(VoiceDraft("never sent")))
        assertEquals(VoiceDraft("never sent"), recovered.snapshots.last().persistableDraft)
    }

    @Test
    fun wordsOfAWithheldFieldStayOnTheDeckAndOutOfTheSavedDraft() {
        val bench = Bench().listening("one")
        val saved = { bench.snapshots.last().persistableDraft }
        // A number field takes over before the recognizer has finished the last words.
        bench.controller.setAside()
        bench.withheld = true
        bench.mic.final("two")
        assertEquals(VoiceDraft("one two"), saved())
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.mic.segment("forty")
        assertEquals(VoiceDraft("one two"), saved())
        // And the other way round.
        bench.controller.setAside()
        bench.withheld = false
        bench.mic.final("five")
        assertEquals("one two forty five", bench.text)
        assertEquals(VoiceDraft("one two"), saved())
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.mic.segment("three")
        assertEquals(VoiceDraft("one two three"), saved())
        assertEquals(listOf("forty", "five"), bench.now.segments.filter { it.withheld }.map { it.text })
    }

    // ---- Cancel ----

    /** The bench's dictations with [store] behind them, as the keyboard service keeps them (VoiceServiceWiringTest). */
    private fun Bench.keepIn(store: VoiceDraftStore) = apply {
        onChanged = { if (it.isActive) store.save(it.persistableDraft) }
        onUndo = { store.keepBeforeUndo(it.asPast) }
        onInserted = { store.closeInserted(it.asPast, again = it.origin == VoiceDraftOrigin.LAST_DICTATION, fieldWithheld = withheld) }
        onEnded = { store.closeWithoutInsert(it.asPast) }
    }

    /** Opens the deck and taps Last, before anything is said. */
    private fun Bench.last(store: VoiceDraftStore) = apply {
        listening()
        assertTrue(controller.showPast(store.past))
    }

    private fun past(vararg texts: String) = texts.map { PastDictation(VoiceDraft(it), "of $it") }

    private val VoiceDraftStore.pastTexts: List<String> get() = past.map { it.words.text }

    @Test
    fun canceledWordsComeBackAsTheLastDictation() {
        val sentences = List(15) { s -> List(10) { w -> "w${s * 10 + w}" }.joinToString(" ", postfix = ".") }
        val prefs = FakePrefs()
        val said = Bench().keepIn(VoiceDraftStore(prefs)).listening(*sentences.dropLast(1).toTypedArray())
        said.mic.partial(sentences.last())
        said.controller.cancel()
        assertEquals(VoiceSessionState.IDLE to false, said.state to said.now.hasAnyText)
        assertTrue("the field is not touched", said.inserted.isEmpty())

        // Also after a restart: a deck without words yet, Last, Insert.
        val store = VoiceDraftStore(prefs)
        assertNull("no unsent draft waits", store.draft)
        val bench = Bench().keepIn(store).last(store)
        assertEquals("the words Cancel cut short are marked as such", 10, bench.now.draft.unconfirmedPlaces.size)
        bench.controller.stop()
        assertEquals(150, bench.inserted.single().wordCount)
        assertEquals(sentences.joinToString(" ").lowercase(), bench.insertedTexts.single().lowercase())

        // Closed with nothing on it, a deck leaves them as they are.
        Bench().keepIn(store).listening().controller.cancel()
        assertEquals(listOf(150), VoiceDraftStore(prefs).past.map { it.words.wordCount })
        assertNull(VoiceDraftStore(prefs).draft)

        // The next dictation that is inserted takes their place.
        val next = Bench().keepIn(store).listening("something else")
        next.controller.stop()
        next.mic.final(null)
        assertEquals(listOf("something else"), VoiceDraftStore(prefs).pastTexts)
    }

    @Test
    fun undoGoesOnToTheDictationBeforeAndLeavesThePastOnesAsTheyAre() {
        val bench = Bench().listening()
        val undone = mutableListOf<String>()
        bench.onUndo = { undone.add(it.draft.text) }
        val all = listOf(PastDictation(VoiceDraft("uh", listOf(0..1)), "c"), PastDictation(VoiceDraft("one two three", listOf(8..12)), "b")) + past("first")
        assertTrue(bench.controller.showPast(all))
        fun assertShown(text: String, id: String) {
            assertEquals(text to id, bench.text to bench.now.id)
            assertEquals(VoiceSessionState.PAUSED to VoiceDraftOrigin.LAST_DICTATION, bench.state to bench.now.origin)
            assertNull(bench.now.persistableDraft)
        }
        assertShown("uh", "c")
        bench.controller.undoLastSegment()
        assertShown("one two three", "b")
        assertEquals(1, bench.now.draft.unconfirmedPlaces.size)
        bench.controller.undoLastSegment()
        assertShown("one two", "b")
        bench.controller.undoLastSegment()
        assertShown("first", "of first")
        bench.controller.undoLastSegment()
        assertEquals("none is left", VoiceSessionState.IDLE, bench.state)
        assertEquals(listOf(VoiceEnd.NO_WORDS, VoiceEnd.CANCELED), bench.ends.map { it.first })
        assertEquals(emptyList<String>(), undone)

        // The one that goes on is the same dictation, and no longer a past one.
        assertTrue(bench.controller.showPast(all.drop(1)))
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        assertEquals("b" to VoiceDraftOrigin.DICTATED, bench.now.id to bench.now.origin)
        bench.controller.undoLastSegment()
        bench.controller.undoLastSegment()
        assertEquals(VoiceSessionState.LISTENING to "", bench.state to bench.text)
        assertEquals(listOf("one two three", "one two"), undone)
    }

    /** An insert that did nothing changes nothing about the dictation. */
    @Test
    fun aDictationPutBackIsTheOneItWas() {
        val spoken = Bench().apply { withheld = true }.listening()
        spoken.mic.final(null)
        spoken.withheld = false
        spoken.timers.last().run()
        spoken.mic.ready()
        spoken.mic.segment("We left.")
        val shown = Bench().apply { controller.showPast(past("one", "two")) }
        for ((name, bench) in mapOf("listened in a number field" to spoken, "a past one" to shown)) {
            bench.controller.stop()
            if (bench.inserted.isEmpty()) bench.mic.final(null)
            val finished = bench.inserted.single()
            assertTrue(bench.controller.putBack(finished))
            val back = bench.now
            val still = finished.copy(sessionId = back.sessionId, state = VoiceSessionState.PAUSED, targetChanged = true, insertTappedAtMs = null)
            assertEquals(name, still, back)
        }
        assertTrue(spoken.now.withheld)
        shown.controller.undoLastSegment()
        assertEquals("two", shown.text)
    }

    /**
     * Speaks numbered words, and cancels, takes back, shows again, goes on, inserts and restarts in any order. Until the next
     * dictation is inserted, everything that was said can still be reached with Last and Undo.
     */
    @Test
    fun nothingSaidIsLostUntilTheNextDictationIsInserted() {
        for (seed in 0 until 300) {
            val rnd = java.util.Random(seed.toLong())
            val prefs = FakePrefs()
            var store = VoiceDraftStore(prefs)
            var bench = Bench().keepIn(store)
            /** What was said in each dictation. */
            val said = HashMap<String, MutableSet<String>>()
            var count = 0
            fun settle() {
                if (bench.state == VoiceSessionState.REARMING) bench.timers.last().run()
                if (bench.controller.isCapturing) bench.mic.ready()
                if (bench.state == VoiceSessionState.FINISHING) bench.mic.final(null)
            }
            repeat(60) { step ->
                val now = bench.now
                when (rnd.nextInt(12)) {
                    in 0..3 -> if (bench.controller.isCapturing) {
                        val words = List(1 + rnd.nextInt(3)) { "w${++count}" }
                        said.getOrPut(now.id) { mutableSetOf() }.addAll(words)
                        if (now.currentPartial.isEmpty() && rnd.nextBoolean()) bench.mic.segment(words.joinToString(" "))
                        else bench.mic.partial((now.currentPartial + " " + words.joinToString(" ")).trim())
                    }
                    4, 5 -> bench.controller.undoLastSegment()
                    6 -> bench.controller.cancel()
                    7 -> if (now.isActive && !now.hasAnyText) bench.controller.showPast(store.past)
                    8 -> if (now.isActive) if (rnd.nextBoolean()) bench.controller.pause() else bench.controller.setAside()
                    9 -> if (now.isActive) if (now.setAside) bench.controller.bringBack() else bench.controller.resume()
                    10 -> {
                        val inserts = bench.inserted.size
                        bench.controller.stop()
                        settle()
                        bench.inserted.drop(inserts).singleOrNull()?.takeIf { it.origin != VoiceDraftOrigin.LAST_DICTATION }?.let { new ->
                            said.keys.retainAll(setOf(new.id))
                        }
                    }
                    11 -> {
                        bench.controller.destroy()
                        store = VoiceDraftStore(prefs)
                        bench = Bench().keepIn(store)
                    }
                }
                if (bench.snapshots.isNotEmpty()) bench.assertShown("seed $seed step $step")
                settle()
                if (!bench.now.isActive) store.draft?.let {
                    // A draft that an earlier process left opens before anything else.
                    bench.controller.showRecovered(it)
                    said.getOrPut(bench.now.id) { mutableSetOf() }.addAll(it.text.split(' '))
                } ?: bench.controller.start().also { settle() }
                val deck = "${bench.text} ${bench.now.currentPartial}"
                val reached = (store.pastTexts + deck).flatMap { it.split(' ') }.toSet()
                assertEquals("seed $seed step $step", emptySet<String>(), said.values.flatten().toSet() - reached)
            }
        }
    }

    /** So that a commit in the recording leads to the rows of its dictation, and an inserted one shown again is another. */
    @Test
    fun aDictationKeepsItsNameUntilItIsInserted() {
        val prefs = FakePrefs()
        var store = VoiceDraftStore(prefs)
        fun Bench.row() = VoiceDictationTable.columns(1L, ended.last().toRecord("canceled", null, null, null, "mixed_08"))["operation_id"]
        val said = Bench().keepIn(store).listening("one", "two")
        val name = said.now.id
        said.controller.undoLastSegment()
        said.controller.cancel()
        assertEquals(name, said.row())

        // Closed again after it went on: still the same one.
        store = VoiceDraftStore(prefs)
        val on = Bench().keepIn(store).last(store)
        assertTrue(on.controller.resume())
        on.mic.ready()
        on.mic.segment("three")
        on.controller.cancel()
        assertEquals(name, on.row())

        val shown = Bench().keepIn(store).last(store)
        assertEquals("one three", shown.text)
        shown.controller.stop()
        assertEquals(name, shown.inserted.single().id)

        // That name is taken now, for its earlier states too.
        for (kept in listOf(store, VoiceDraftStore(prefs))) {
            assertEquals(listOf("one three", "one", "one two"), kept.pastTexts)
            assertEquals(1, kept.past.map { it.id }.distinct().size)
            assertFalse(kept.past.any { it.id == name })
        }
        val next = Bench().keepIn(store).listening("four")
        next.controller.stop()
        next.mic.final(null)
        assertFalse(store.past.single().id == next.inserted.single().id)
        assertFalse(next.inserted.single().id == name)
    }

    /** Fifteen sentences of ten words each. */
    private val longOne = List(15) { s -> List(10) { w -> "W${s * 10 + w}" }.joinToString(" ", postfix = ".") }

    /** The recognizer hears something before Last is tapped, and the deck is closed again with that on it. */
    @Test
    fun aSoundHeardBeforeLastIsTappedReplacesNothing() {
        for ((name, close) in mapOf<String, Bench.() -> Unit>("Cancel" to { controller.cancel() }, "Undo, Cancel" to { controller.undoLastSegment(); controller.cancel() })) {
            val prefs = FakePrefs()
            val store = VoiceDraftStore(prefs)
            Bench().keepIn(store).listening(*longOne.toTypedArray()).controller.cancel()
            repeat(3) {
                val stray = Bench().keepIn(store).listening()
                stray.mic.partial("uh")
                stray.close()
            }
            for (kept in listOf(store, VoiceDraftStore(prefs))) {
                val bench = Bench().keepIn(kept).last(kept)
                assertEquals(name, "uh", bench.text)
                assertTrue(bench.controller.undoLastSegment())
                assertEquals("$name: the dictation before it", longOne.joinToString(" "), bench.text)
            }
        }
    }

    @Test
    fun aNumberSaidIntoANumberFieldLeavesTheWordsThatAreStored() {
        for (how in listOf<Bench.() -> Unit>({ controller.cancel() }, { controller.stop(); mic.final(null) })) {
            val prefs = FakePrefs()
            val store = VoiceDraftStore(prefs)
            Bench().keepIn(store).listening("said before").controller.cancel()
            val number = Bench().keepIn(store).apply { withheld = true }.listening("forty two")
            number.how()
            assertEquals(listOf("said before"), VoiceDraftStore(prefs).pastTexts)
            assertEquals(listOf("forty two", "said before"), store.pastTexts)
            assertFalse(prefs.stored.values.any { "forty" in it.orEmpty() })
        }
    }

    @Test
    fun wordsOfAMessageAreKeptWhenTheDictationGoesOnInANumberField() {
        val backInTheMessage: Bench.() -> Unit = { controller.setAside(); mic.final(null); withheld = false; controller.stop() }
        for (how in listOf<Bench.() -> Unit>({ controller.cancel() }, backInTheMessage)) {
            val prefs = FakePrefs()
            val store = VoiceDraftStore(prefs)
            val bench = Bench().keepIn(store).listening("We need bricks.")
            bench.controller.setAside()
            bench.mic.final(null)
            bench.withheld = true
            assertTrue(bench.controller.resume())
            bench.mic.ready()
            bench.mic.segment("forty two")
            bench.how()
            assertEquals(listOf("We need bricks. Forty two"), store.pastTexts)
            assertEquals(listOf("We need bricks."), VoiceDraftStore(prefs).pastTexts)
            assertFalse(prefs.stored.values.any { "orty" in it.orEmpty() })
        }
    }

    @Test
    fun wordsTakenBackWithUndoComeBackWithLast() {
        val ways = mapOf<String, Bench.() -> Unit>(
            "one finished piece, listening" to { mic.segment(longOne.first()); controller.undoLastSegment(); controller.cancel() },
            "words still being recognized" to { mic.partial(longOne.first()); controller.undoLastSegment(); controller.cancel() },
            "one piece on a still deck" to { mic.segment(longOne.first()); controller.pause(); mic.final(null); controller.undoLastSegment() },
            "while Insert waits for them" to { mic.partial(longOne.first()); controller.stop(); controller.undoLastSegment() },
        )
        for ((name, undo) in ways) {
            val prefs = FakePrefs()
            val store = VoiceDraftStore(prefs)
            store.closeWithoutInsert(past("said before").single())
            val slip = Bench().keepIn(store).listening()
            slip.undo()
            assertEquals(name, VoiceSessionState.IDLE, slip.state)
            for (kept in listOf(store, VoiceDraftStore(prefs))) {
                assertEquals(name, longOne.first(), Bench().keepIn(kept).last(kept).text)
            }
        }
    }

    @Test
    fun wordsCanceledInAWithheldFieldComeBackWithoutReachingStorage() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        store.closeWithoutInsert(past("said before").single())
        val stored = prefs.stored.toMap()
        val bench = Bench().keepIn(store)
        bench.withheld = true
        bench.listening("forty two")
        bench.mic.partial("eleven")
        bench.controller.cancel()
        assertEquals("nothing of it, and the one before", stored, prefs.stored)

        bench.withheld = false
        bench.last(store)
        assertEquals("forty two eleven", bench.text)
        assertTrue("and still may not be stored", bench.now.segments.all { it.withheld })
        bench.controller.stop()
        assertEquals(listOf("forty two eleven"), bench.insertedTexts)
        assertEquals("known to that process only", stored, prefs.stored)
    }

    // ---- What the recognizer says about the words ----

    private val VoiceSessionSnapshot.certainties: String get() = draft.words.joinToString("") { "${it.certainty ?: 0}" }
    private val VoiceSessionSnapshot.times: List<Long?> get() = draft.words.map { it.startMs }

    @Test
    fun certaintyAndTimeStayWithTheirWords() {
        val bench = Bench()
        assertTrue(bench.controller.start())
        bench.pass(300)
        bench.mic.ready()
        bench.pass(4_000)
        bench.mic.segment("We need", HeardPart("We", 5, 200), HeardPart("need", 4, 900))
        assertEquals("54", bench.now.certainties)
        assertEquals("counted from the start of the dictation", listOf(500L, 1_200L), bench.now.times)

        // It goes on after a pause: the word loses its capital, not what is known about it.
        bench.mic.segment("The bricks today", HeardPart("The", 3, 2_500), HeardPart("bricks", 1, 3_000))
        assertEquals("We need the bricks today", bench.text)
        assertEquals("54310", bench.now.certainties)
        assertEquals(listOf(500L, 1_200L, 2_800L, 3_300L, null), bench.now.times)

        // Another session counts its times from its own beginning.
        bench.mic.final(null)
        bench.timers.last().run()
        bench.pass(700)
        bench.mic.ready()
        bench.pass(1_000)
        bench.mic.partial("or")
        assertEquals("shown and not finished", "54310", bench.now.certainties)
        bench.mic.segment("Or not", HeardPart("Or", 2, 100), HeardPart("not", 5, 400))
        assertEquals("5431025", bench.now.certainties)
        assertEquals(listOf(5_100L, 5_400L), bench.now.times.takeLast(2))

        assertTrue(bench.controller.undoLastSegment())
        assertEquals("54310", bench.now.certainties)
        bench.controller.pause()
        bench.mic.final("Then", HeardPart("Then", 4, 0))
        assertEquals("543104", bench.now.certainties)
        assertNull("without a time", bench.now.times.last())
        bench.controller.stop()
        assertEquals("543104", bench.inserted.single().certainties)
    }

    @Test
    fun whatTheRecognizerDidNotSayIsUnknown() {
        val bench = Bench().listening("no more")
        bench.mic.partial("and never")
        bench.mic.error(VoiceError.NETWORK)
        assertEquals("nothing said about them, and never finished", "0000", bench.now.certainties)
        assertEquals(List(4) { null }, bench.now.times)

        // The words of a draft that was read back count as unknown, also when speaking goes on after them.
        val again = Bench()
        assertTrue(again.controller.showRecovered(bench.now.draft))
        assertTrue(again.controller.resume())
        again.mic.ready()
        again.pass(2_000)
        again.mic.segment("Sure", HeardPart("Sure", 5, 500))
        assertEquals("00005", again.now.certainties)
        assertNull("when that dictation began is lost", again.now.times.last())
    }

    @Test
    fun theTimesCountFromWhenTheRecognizerFirstListens() {
        val bench = Bench()
        assertTrue(bench.controller.start())
        bench.pass(300)
        bench.mic.ready()
        bench.pass(700)
        bench.mic.ready()
        bench.pass(1_000)
        bench.mic.segment("We left", HeardPart("We", 5, 200), HeardPart("left", 5, 1_500))
        assertEquals(listOf(500L, 1_800L), bench.now.times)
        assertEquals(300L, bench.now.timing!!.micOpenMs)
    }

    @Test
    fun aTimeCountedFromSomewhereElseIsNotKnown() {
        val bench = Bench()
        assertTrue(bench.controller.start())
        bench.mic.partial("one")
        bench.pass(3_000)
        bench.mic.segment("one", HeardPart("one", 5, 500))
        assertNull("it never said that it listens", bench.now.times.single())
        assertEquals("5", bench.now.certainties)

        val clock = Bench().listening()
        clock.pass(3_000)
        clock.mic.segment("one two three", HeardPart("one", 5, 1_790_000_000_000), HeardPart("two", 5, 3_000), HeardPart("three", 5, 3_001))
        assertEquals("a time of day, and one that is still to come", listOf(null, 3_000L, null), clock.now.times)
    }

    @Test
    fun theNumberOfOtherReadingsStaysWithItsPiece() {
        val bench = Bench().listening()
        val text = "we need the bricks"
        bench.mic.listener.onSegment(heardSpeech(listOf(text), emptyList(), listOf(listOf(HeardStretch(12, 18, listOf("bridge", "brick"))))))
        bench.mic.segment("and more")
        assertEquals(listOf(listOf(2), null), bench.now.segments.map { it.otherReadings })
        assertEquals("the readings go no further", "we need the bricks and more", bench.text)
        assertFalse(bench.snapshots.any { "bridge" in it.toString() } || bench.logs.any { "bridge" in it })
    }

    // ---- How long it took ----

    @Test
    fun listeningTimeCountsOnlyTheOpenMicrophone() {
        val bench = Bench()
        assertTrue(bench.controller.start())
        bench.pass(300)
        bench.mic.ready()
        bench.pass(700)
        bench.mic.partial("one")
        bench.pass(1_000)
        bench.mic.error(VoiceError.TIMEOUT)
        bench.pass(120)
        bench.timers.last().run()
        bench.pass(80)
        bench.mic.ready()
        bench.pass(2_000)
        bench.controller.pause()
        bench.pass(500)
        bench.mic.final("two")
        bench.pass(60_000)
        assertTrue(bench.controller.resume())
        bench.mic.ready()
        bench.pass(3_000)
        bench.controller.stop()
        val stoppedAt = bench.wallMs
        bench.pass(400)
        bench.mic.final("three")
        assertEquals(
            VoiceTiming(
                startedAtMs = 1_000_000L,
                endedAtMs = stoppedAt,
                listeningMs = 1_700 + 2_000 + 3_000,
                firstWordMs = 1_000,
                engine = "test_engine",
                micOpenMs = 300,
                earlyEnds = 1,
                earlyClosedMs = 120 + 80,
            ),
            bench.inserted.single().timing,
        )
        assertEquals("of the last recognizer", WordSources(text = 3, saved = 1), bench.inserted.single().listed)
    }

    /** The recognizer closes it when the speaker falls silent, and works on the words after that. */
    @Test
    fun aRecognizerThatEndsByItselfHadClosedTheMicrophoneWithTheLastSpeech() {
        val ends = mapOf<String, Bench.() -> Unit>(
            "final" to { mic.final("three") },
            "segment, session end" to { mic.segment("three"); pass(5); mic.listener.onEndOfSegmentedSession() },
            "nothing recognized" to { mic.error(VoiceError.NO_MATCH) },
        )
        for ((name, end) in ends) for (delay in listOf(0L, 300L, 1_000L)) {
            val bench = Bench()
            assertTrue(bench.controller.start())
            bench.pass(300)
            bench.mic.ready()
            bench.pass(500)
            bench.mic.speaks()
            bench.pass(2_000)
            // A pause in which it goes on listening, and speech that begins again.
            bench.mic.silent()
            bench.pass(200)
            bench.mic.segment("one two")
            bench.pass(3_000)
            bench.mic.speaks()
            bench.pass(1_000)
            bench.mic.silent()
            val closedAt = bench.wallMs
            bench.pass(delay)
            val before = bench.upMs
            bench.end()
            val answered = bench.upMs - before
            assertEquals(VoiceSessionState.REARMING, bench.state)
            assertEquals("$name $delay", listOf(6_700L, closedAt), bench.now.timing!!.let { listOf(it.listeningMs, it.endedAtMs) })
            bench.pass(120)
            bench.timers.last().run()
            bench.pass(80)
            bench.mic.ready()
            assertEquals("$name $delay", listOf(1L, delay + answered + 200L), bench.now.timing!!.let { listOf(it.earlyEnds.toLong(), it.earlyClosedMs) })
        }
    }

    /** Then nothing says that it had closed the microphone before. */
    @Test
    fun aRecognizerThatFailsOrIsStoppedHadListenedUntilThen() {
        val ends = mapOf<String, Bench.() -> Unit>(
            "error" to { mic.error(VoiceError.SERVER) },
            "nobody spoke" to { mic.error(VoiceError.TIMEOUT) },
            "Pause" to { controller.pause() },
            "Cancel" to { controller.cancel() },
            "Insert" to { controller.stop() },
            "speaking when it ended" to { mic.speaks(); mic.final("two") },
        )
        for ((name, end) in ends) {
            val bench = Bench().listening()
            bench.mic.speaks()
            bench.pass(1_000)
            bench.mic.silent()
            bench.mic.segment("one")
            bench.pass(4_000)
            bench.end()
            val timing = (bench.ended.singleOrNull() ?: bench.now).timing!!
            assertEquals(name, listOf(5_000L, bench.wallMs), listOf(timing.listeningMs, timing.endedAtMs))
        }
        // The silence before the next recognizer says nothing about that one.
        val next = Bench().listening()
        next.mic.speaks()
        next.pass(1_000)
        next.mic.silent()
        next.mic.final("one")
        next.timers.last().run()
        next.mic.ready()
        next.pass(2_000)
        next.mic.final("two")
        assertEquals(3_000L, next.now.timing!!.listeningMs)
        // A recognizer that only says when somebody speaks.
        val sparse = Bench()
        assertTrue(sparse.controller.start())
        sparse.pass(500)
        sparse.mic.speaks()
        assertEquals(VoiceSessionState.LISTENING, sparse.state)
        sparse.pass(700)
        sparse.mic.silent()
        sparse.pass(400)
        sparse.mic.final("one")
        assertEquals(700L, sparse.now.timing!!.listeningMs)
    }

    @Test
    fun timingSaysWhatIsNotKnown() {
        // The recognizer failed before it listened: no microphone time, and no time it closed.
        val failed = Bench()
        assertTrue(failed.controller.start())
        failed.pass(200)
        failed.mic.error(VoiceError.NETWORK)
        assertEquals(VoiceTiming(startedAtMs = 1_000_000L, engine = "test_engine"), failed.ended.single().timing)
        assertEquals("it had got them", WordSources(text = 1, saved = 1), failed.ended.single().listed)

        // Listened, and nothing was said: no first word.
        val silent = Bench().listening()
        silent.pass(5_000)
        silent.controller.cancel()
        val timing = silent.ended.single().timing!!
        assertEquals(5_000L, timing.listeningMs)
        assertNull(timing.firstWordMs)

        // A recognizer that shows nothing until an utterance is finished: that is when words appear.
        val sparse = Bench().listening()
        sparse.pass(2_500)
        sparse.mic.segment("one")
        assertEquals(2_500L, sparse.now.timing!!.firstWordMs)

        // Words that go back on the deck keep their times.
        val kept = Bench().listening("one")
        kept.pass(1_000)
        kept.controller.stop()
        kept.mic.final("")
        val finished = kept.inserted.single()
        assertTrue(kept.controller.putBack(finished))
        assertTrue(kept.controller.resume())
        kept.mic.ready()
        kept.pass(500)
        kept.controller.stop()
        kept.mic.final("two")
        assertEquals(1_500L, kept.inserted.last().timing!!.listeningMs)
        assertEquals(finished.timing!!.firstWordMs, kept.inserted.last().timing!!.firstWordMs)
    }

    /** Its times are lost with the beginning, but which words the recognizer got is known. */
    @Test
    fun theRowOfADictationThatWentOnSaysHowManyWordsTheRecognizerGot() {
        val starts = mapOf<String, Bench.() -> Boolean>(
            "a past one" to { controller.showPast(past("one")) },
            "a draft after a restart" to { controller.showRecovered(VoiceDraft("one")) },
        )
        for ((name, show) in starts) {
            val bench = Bench()
            fun row() = VoiceDictationTable.columns(7L, bench.now.toRecord("canceled", null, null, null, "mixed_08"))
            assertTrue(bench.show())
            assertNull("$name: no recognizer yet", row()["listed_text"])
            assertTrue(bench.controller.resume())
            bench.mic.ready()
            bench.pass(1_000)
            bench.mic.segment("two")
            val columns = row()
            assertEquals(name, listOf(1L, 0L, 1L, 0L), listOf("listed_text", "listed_mended", "listed_saved", "listed_learned").map(columns::get))
            for (time in listOf("started_at_ms", "listening_ms", "mic_open_ms", "early_ends", "early_closed_ms", "engine")) assertNull("$name $time", columns[time])

            // One that gets no recognizer after it has no counts.
            bench.controller.cancel()
            bench.available = false
            assertFalse(bench.controller.start())
            assertNull(name, bench.ended.last().listed)
        }
    }

    @Test
    fun onlyAnEndThatNobodyAskedForIsAnEarlyOne() {
        fun VoiceSessionSnapshot.early() = timing!!.let { it.earlyEnds to it.earlyClosedMs }

        val asked = Bench().listening("one")
        asked.mic.partial("two")
        assertTrue(asked.controller.undoLastSegment())
        asked.pass(500)
        asked.timers.last().run()
        asked.mic.ready()
        asked.controller.pause()
        asked.mic.final("three")
        asked.pass(60_000)
        assertTrue(asked.controller.resume())
        asked.mic.ready()
        asked.controller.stop()
        asked.mic.error(VoiceError.NO_MATCH)
        assertEquals("Undo, Pause and Insert", 0 to 0L, asked.inserted.single().early())

        // The microphone was closed until the user no longer waited for it.
        for ((name, end) in mapOf<String, Bench.() -> Unit>("Insert" to { controller.stop() }, "Pause" to { controller.pause() }, "Cancel" to { controller.cancel() })) {
            val bench = Bench().listening("one")
            bench.mic.final(null)
            bench.pass(90)
            bench.end()
            bench.pass(5_000)
            assertEquals(name, 1 to 90L, (bench.inserted + bench.ended).singleOrNull()?.early() ?: bench.now.early())
        }

        val failed = Bench().listening("one")
        failed.mic.error(VoiceError.SERVER)
        failed.pass(60_000)
        assertTrue(failed.controller.resume())
        failed.mic.ready()
        assertEquals("an error, which the deck shows", 1 to 0L, failed.now.early())
    }

    /** The user's own time between the taps is not in it. */
    @Test
    fun theWaitAfterInsertIsThatOfEveryTap() {
        fun Bench.waited() = upMs - inserted.last().insertTappedAtMs!!
        val stops = mapOf<String, Bench.() -> Unit>(
            "last words not confirmed" to { pass(1_500); mic.final(null) },
            "no answer" to { pass(1_500); mic.error(VoiceError.NETWORK_TIMEOUT) },
            "an error" to { pass(1_500); mic.error(VoiceError.NETWORK) },
            "Pause after Insert" to { pass(1_500); controller.pause(); pass(700); mic.final("two") },
            "typing after Insert" to { pass(1_500); controller.setAside(); pass(700); mic.final("two") },
            "Insert that did nothing" to {
                pass(1_000)
                mic.final("two")
                pass(500)
                assertTrue(controller.putBack(inserted.removeLast()))
            },
        )
        for ((name, stop) in stops) {
            val bench = Bench().listening("one")
            bench.mic.partial("two")
            bench.controller.stop()
            bench.stop()
            assertTrue(name, bench.inserted.isEmpty())
            bench.pass(9_000)
            bench.controller.stop()
            bench.pass(40)
            assertEquals(name, 1_540L, bench.waited())

            // The next dictation begins without it.
            bench.listening("three").controller.stop()
            bench.pass(30)
            bench.mic.final(null)
            assertEquals(name, 30L, bench.waited())
        }
        val shown = Bench()
        assertTrue(shown.controller.showPast(past("one")))
        shown.pass(9_000)
        shown.controller.stop()
        assertEquals("a past one", 0L, shown.waited())
    }

    @Test
    fun theWaitAfterInsertBeginsWithTheFirstTapForTheSameWords() {
        val bench = Bench().listening("one")
        assertNull(bench.now.insertTappedAtMs)
        bench.mic.partial("two")
        bench.pass(1_000)
        bench.controller.stop()
        val tapped = bench.upMs
        bench.pass(300)
        bench.controller.stop()
        assertEquals(tapped, bench.now.insertTappedAtMs)
        bench.pass(200)
        bench.mic.final("two")
        assertEquals(tapped, bench.inserted.single().insertTappedAtMs)
        assertNull(bench.now.insertTappedAtMs)

        val paused = Bench().listening("one")
        paused.controller.pause()
        paused.pass(200)
        val tappedThen = paused.upMs
        paused.controller.stop()
        paused.pass(100)
        paused.mic.final("two")
        assertEquals("Insert while it still finished for Pause", tappedThen, paused.inserted.single().insertTappedAtMs)
    }

    /** RecordedRowsWiringTest: such a dictation gets no row at all. */
    @Test
    fun aDictationKnowsThatItListenedWhereNothingIsStored() {
        val bench = Bench().apply { withheld = true }.listening()
        bench.withheld = false
        bench.controller.setAside()
        bench.mic.final(null)
        assertEquals("nothing said, and ended in another field", listOf(true), bench.ended.map { it.withheld })
        assertFalse(bench.listening("one").now.withheld)

        val spoken = Bench().apply { withheld = true }.listening("forty two")
        spoken.withheld = false
        spoken.controller.cancel()
        assertTrue(spoken.ended.single().withheld)

        // It listened there first, and went on elsewhere more than once.
        val on = Bench().apply { withheld = true }.listening()
        on.withheld = false
        for (words in listOf("one", "two")) {
            on.mic.final(null)
            on.timers.last().run()
            on.mic.ready()
            on.mic.segment(words)
        }
        assertTrue(on.now.segments.none { it.withheld })
        assertTrue(on.now.withheld)

        // Words from there that are shown again bring it along.
        val shown = Bench()
        assertTrue(shown.controller.showPast(listOf(PastDictation(VoiceDraft("bricks forty two", withheld = listOf(7..15)), "a"))))
        assertTrue(shown.now.withheld)
        assertTrue(shown.controller.resume())
        shown.mic.ready()
        shown.mic.segment("and more")
        assertTrue(shown.now.withheld)
        assertEquals("bricks and more", shown.now.persistableDraft?.text)
    }

    /** A made-up dictation with everything in it, counted, against what happened in it. */
    @Test
    fun theRowOfADictationSaysWhatHappenedInIt() {
        val bench = Bench()
        assertTrue(bench.controller.start())
        bench.pass(250)
        bench.mic.ready()
        bench.pass(2_000)
        val parts = listOf(HeardPart("Zorbix", 2, 200), HeardPart("came", 5, 900), HeardPart("late.", 4, 1_300))
        bench.mic.listener.onSegment(heardSpeech(listOf("Zorbix came late."), parts, listOf(listOf(HeardStretch(0, 6, listOf("sore bricks", "Zorbis"))))))
        bench.pass(1_000)
        // The recognizer ends by itself, and the microphone is closed for 300 ms.
        bench.mic.listener.onEndOfSegmentedSession()
        bench.pass(120)
        bench.timers.last().run()
        bench.pass(180)
        bench.mic.ready()
        bench.pass(1_500)
        bench.mic.segment("We left", HeardPart("We", 5, 100), HeardPart("left", 5, 400))
        assertTrue("taken back: these words are in no count", bench.controller.undoLastSegment())
        bench.mic.partial("we waited")
        bench.pass(500)
        bench.mic.error(VoiceError.NETWORK)
        bench.pass(60_000)
        assertTrue(bench.controller.resume())
        bench.pass(100)
        bench.mic.ready()
        bench.pass(1_000)
        bench.controller.stop()
        bench.pass(400)
        bench.mic.final("for Quasnir", HeardPart("for", 5, 300))

        val finished = bench.inserted.single()
        assertEquals("Zorbix came late. We waited for Quasnir", finished.draft.text)
        val row = VoiceDictationTable.columns(
            7L,
            finished.toRecord("applied", null, bench.wallMs, bench.upMs - finished.insertTappedAtMs!!, "mixed_08"),
        )
        assertEquals(
            mapOf(
                "session_id" to 7L,
                "operation_id" to finished.id,
                "started_at_ms" to 1_000_000L,
                "ended_at_ms" to 1_066_650L,
                "listening_ms" to 3_000L + 2_000L + 1_000L,
                "first_word_ms" to 2_250L,
                "inserted_at_ms" to 1_067_050L,
                "char_count" to 39L,
                "word_count" to 7L,
                "segment_count" to 3L,
                "unconfirmed_words" to 2L,
                "outcome" to "applied",
                "error_code" to null,
                "engine" to "test_engine",
                "qwerty_design" to "mixed_08",
                "mic_open_ms" to 250L,
                "early_ends" to 2L,
                "early_closed_ms" to 300L,
                "insert_ms" to 400L,
                "listed_text" to 3L,
                "listed_mended" to 0L,
                "listed_saved" to 1L,
                "listed_learned" to 0L,
                "word_certainty" to "2540050",
                "word_start_ms" to "[450,1150,1550,null,null,65950,null]",
                "other_reading_stretches" to 1L,
                "other_readings" to 2L,
            ),
            row,
        )
    }
}
