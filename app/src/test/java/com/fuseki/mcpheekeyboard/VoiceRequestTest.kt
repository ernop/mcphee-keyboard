package com.fuseki.mcpheekeyboard

import android.speech.RecognizerIntent
import com.fuseki.mcpheekeyboard.voice.dictationRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class VoiceRequestTest {

    private fun request(sdk: Int, words: List<String> = listOf("Zorbix", "Quasnir")) =
        dictationRequest(language = "en-US", callingPackage = "com.example.keys", sdk = sdk, words = words)

    /** How Google's two recognizers read each value, as found in the code of both in the system image of Android 17. */
    private val readAs: Map<String, Class<*>> = mapOf(
        RecognizerIntent.EXTRA_LANGUAGE_MODEL to String::class.java,
        RecognizerIntent.EXTRA_LANGUAGE to String::class.java,
        RecognizerIntent.EXTRA_CALLING_PACKAGE to String::class.java,
        RecognizerIntent.EXTRA_SEGMENTED_SESSION to String::class.java,
        RecognizerIntent.EXTRA_ENABLE_FORMATTING to String::class.java,
        RecognizerIntent.EXTRA_PREFER_OFFLINE to Boolean::class.javaObjectType,
        RecognizerIntent.EXTRA_PARTIAL_RESULTS to Boolean::class.javaObjectType,
        RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS to Boolean::class.javaObjectType,
        RecognizerIntent.EXTRA_ENABLE_BIASING_DEVICE_CONTEXT to Boolean::class.javaObjectType,
        RecognizerIntent.EXTRA_REQUEST_WORD_CONFIDENCE to Boolean::class.javaObjectType,
        RecognizerIntent.EXTRA_REQUEST_WORD_TIMING to Boolean::class.javaObjectType,
        RecognizerIntent.EXTRA_MAX_RESULTS to Int::class.javaObjectType,
        RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS to Int::class.javaObjectType,
        RecognizerIntent.EXTRA_BIASING_STRINGS to ArrayList::class.java,
    )

    /** A value of another type is dropped there without an error: long listening was lost that way. */
    @Test
    fun everyValueHasTheTypeThatTheRecognizersRead() {
        for (sdk in 31..37) {
            for ((name, value) in request(sdk)) assertEquals("$name on $sdk", readAs[name], value.javaClass)
        }
        assertEquals("every one of them is asked for", readAs.keys, request(sdk = 37).keys)
        assertTrue((request(sdk = 37)[RecognizerIntent.EXTRA_BIASING_STRINGS] as ArrayList<*>).all { it is String })
    }

    @Test
    fun theUsersWordsGoAlongInTheirOrder() {
        assertEquals(arrayListOf("Zorbix", "Quasnir"), request(sdk = 33)[RecognizerIntent.EXTRA_BIASING_STRINGS])
        assertFalse("an empty list is refused", RecognizerIntent.EXTRA_BIASING_STRINGS in request(sdk = 33, words = emptyList()))
        assertFalse("known from Android 13 on", RecognizerIntent.EXTRA_BIASING_STRINGS in request(sdk = 32))
    }

    /**
     * Google's recognizers read the length with `getIntExtra`. A Long reads as 0 there; they then ignore the long
     * session, and dictation breaks off at the first pause. An Int and a Long are not equal here either.
     */
    @Test
    fun theRequestAsksForOneSessionThatGoesOnThroughPauses() {
        val extras = request(sdk = 33)
        assertEquals(
            mapOf<String, Any>(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL to RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                RecognizerIntent.EXTRA_LANGUAGE to "en-US",
                RecognizerIntent.EXTRA_PREFER_OFFLINE to true,
                RecognizerIntent.EXTRA_PARTIAL_RESULTS to true,
                RecognizerIntent.EXTRA_MAX_RESULTS to 3,
                RecognizerIntent.EXTRA_CALLING_PACKAGE to "com.example.keys",
                RecognizerIntent.EXTRA_SEGMENTED_SESSION to RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS to 300_000,
                RecognizerIntent.EXTRA_ENABLE_FORMATTING to RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY,
                RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS to false,
                RecognizerIntent.EXTRA_BIASING_STRINGS to arrayListOf("Zorbix", "Quasnir"),
                RecognizerIntent.EXTRA_ENABLE_BIASING_DEVICE_CONTEXT to true,
            ),
            extras,
        )
        assertTrue("the extra that the session names is set", extras[extras[RecognizerIntent.EXTRA_SEGMENTED_SESSION]] is Int)
    }

    @Test
    fun fromAndroid14OnItIsAskedAboutEachWord() {
        val added = request(sdk = 34) - request(sdk = 33).keys
        assertEquals(mapOf<String, Any>(RecognizerIntent.EXTRA_REQUEST_WORD_CONFIDENCE to true, RecognizerIntent.EXTRA_REQUEST_WORD_TIMING to true), added)
        assertEquals("they answer only when they may not use the internet", true, request(sdk = 34)[RecognizerIntent.EXTRA_PREFER_OFFLINE])
    }

    /** VoiceDictationControllerTest: what is made of it. */
    @Test
    fun everythingThatTheRecognizerReportsIsHeard() {
        val source = ServiceSource.main.resolve("voice/VoiceDictationController.kt").readText()
        val reports = listOf(
            "onReadyForSpeech(params: Bundle?) = listener.onReadyForSpeech()",
            "onBeginningOfSpeech() = listener.onBeginningOfSpeech()",
            "onEndOfSpeech() = listener.onEndOfSpeech()",
            "onError(error: Int) = listener.onError(error)",
            "onEndOfSegmentedSession() = listener.onEndOfSegmentedSession()",
        )
        for (report in reports) assertTrue(report, "override fun $report" in source)
        val partial = source.substringAfter("override fun onPartialResults(").substringBefore("override fun")
        for (part in listOf("getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)", "listener.onPartialText(partial)")) assertTrue(part, part in partial)
    }

    /** HeardSpeechTest: what is made of it. */
    @Test
    fun everythingThatAResultSaysIsRead() {
        val source = ServiceSource.main.resolve("voice/VoiceDictationController.kt").readText()
        assertTrue("override fun onSegmentResults(segmentResults: Bundle) = listener.onSegment(heardIn(segmentResults))" in source)
        assertTrue("override fun onResults(results: Bundle?) = listener.onFinal(heardIn(results))" in source)
        val heard = ServiceSource.main.resolve("voice/HeardSpeech.kt").readText()
        val read = listOf(
            "results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()",
            "results.getParcelableArrayList(SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart::class.java).orEmpty()",
            "if (results == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return heardSpeech(texts, emptyList(), null)",
            "return heardSpeech(texts, parts.map { HeardPart(it.formattedText ?: it.rawText, it.confidenceLevel, it.timestampMillis) }, stretchesIn(results))",
            "results.getParcelableArrayList(SpeechRecognizer.RESULTS_ALTERNATIVES, Parcelable::class.java) ?: return null",
            // As Android documents it, and as Google's recognizer sends it.
            "is AlternativeSpans -> stretches.spans.map { HeardStretch(it.startPosition, it.endPosition, it.alternatives) }",
            "is Bundle -> stretches.getParcelableArrayList(\"alternative_spans\", Bundle::class.java).orEmpty().map {",
            "HeardStretch(it.getInt(\"start\"), it.getInt(\"end\"), it.getStringArrayList(\"alternatives\").orEmpty())",
        )
        for (part in read) assertTrue(part, part in heard)
    }

    /** Sessions in segments came with Android 13. The length alone would hold every word back until Insert. */
    @Test
    fun anOlderAndroidIsAskedForOrdinarySessions() {
        assertEquals(
            setOf(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.EXTRA_LANGUAGE, RecognizerIntent.EXTRA_PREFER_OFFLINE,
                RecognizerIntent.EXTRA_PARTIAL_RESULTS, RecognizerIntent.EXTRA_MAX_RESULTS, RecognizerIntent.EXTRA_CALLING_PACKAGE,
            ),
            request(sdk = 32).keys,
        )
    }

    @Test
    fun theRecognizerGetsThatRequestAndNothingElse() {
        val source = ServiceSource.main.resolve("voice/VoiceDictationController.kt").readText()
        assertTrue("for ((name, value) in dictationRequest(langTag, context.packageName, Build.VERSION.SDK_INT, words)) when (value) {" in source)
        val put = Regex("""is (\w+) -> intent\.putExtra\(name, value\)""").findAll(source).map { it.groupValues[1] }.toList()
        assertEquals("a Long is refused", listOf("Int", "Boolean", "String"), put)
        assertTrue("is ArrayList<*> -> intent.putStringArrayListExtra(name, value.mapTo(ArrayList()) { it as String })" in source)
        assertEquals("nowhere else", put.size + 1, Regex("""\.put\w*Extras?\(""").findAll(source).count())
        assertTrue("override fun startListening(words: List<String>) = rec.startListening(intentFor(words))" in source)
    }

    /** VoiceDictationControllerTest: what follows from the two answers. */
    @Test
    fun onlyThePhonesOwnRecognizerIsOpenedAndAndroidIsAskedWhetherItMayUseTheInternet() {
        val all = ServiceSource.main.walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertEquals(1, all.split("createOnDeviceSpeechRecognizer(").size - 1)
        for (other in listOf("createSpeechRecognizer(", "voice_recognition_service")) assertFalse(other, other in all)
        val source = ServiceSource.main.resolve("voice/VoiceDictationController.kt").readText()
        assertTrue(
            "if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return null" in source,
        )
        assertTrue("override val mayUseInternet = recognizerMayUseInternet()" in source)
        assertTrue("getIdentifier(\"config_defaultOnDeviceSpeechRecognitionService\", \"string\", \"android\")" in source)
        assertTrue("val app = if (id == 0) null else ComponentName.unflattenFromString(context.getString(id))?.packageName" in source)
        assertTrue("val shown = app != null && runCatching { context.packageManager.getPackageInfo(app, 0) }.isSuccess" in source)
        assertTrue(
            "an app that Android does not show may have the permission",
            "return !shown || context.packageManager.checkPermission(Manifest.permission.INTERNET, app) == PackageManager.PERMISSION_GRANTED" in source,
        )
        val manifest = Files.readString(Path.of("src/main/AndroidManifest.xml"))
        assertTrue("shown because of this", "android.speech.RecognitionService" in manifest.substringAfter("<queries>").substringBefore("</queries>"))
    }
}
