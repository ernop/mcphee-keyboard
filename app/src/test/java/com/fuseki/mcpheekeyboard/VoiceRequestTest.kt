package com.fuseki.mcpheekeyboard

import android.speech.RecognizerIntent
import com.fuseki.mcpheekeyboard.voice.dictationRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRequestTest {

    private fun request(sdk: Int) = dictationRequest(language = "en-US", callingPackage = "com.example.keys", sdk = sdk)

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
            ),
            extras,
        )
        assertTrue("the extra that the session names is set", extras[extras[RecognizerIntent.EXTRA_SEGMENTED_SESSION]] is Int)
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
        assertTrue("for ((name, value) in dictationRequest(langTag, context.packageName, Build.VERSION.SDK_INT)) when (value) {" in source)
        val put = Regex("""is (\w+) -> intent\.putExtra\(name, value\)""").findAll(source).map { it.groupValues[1] }.toList()
        assertEquals("a Long is refused", listOf("Int", "Boolean", "String"), put)
        assertEquals("nowhere else", put.size, Regex("""putExtras?\(""").findAll(source).count())
    }
}
