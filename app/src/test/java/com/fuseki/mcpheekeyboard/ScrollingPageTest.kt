package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app's own long pages while the keyboard is open. */
class ScrollingPageTest {

    private val res = ServiceSource.main.resolve("../../../../res/layout").canonicalFile

    /** A tapped field would stay covered by the keyboard. */
    @Test
    fun noScrollViewTakesTheInsetsItself() {
        val layouts = res.listFiles().orEmpty().toList()
        assertTrue("$layouts", layouts.size >= 3)
        val inLayouts = layouts.filter { file ->
            Regex("""<[\w.]*ScrollView[^>]*fitsSystemWindows""").containsMatchIn(file.readText())
        }
        val inCode = ServiceSource.main.walk().filter { it.extension == "kt" }.filter { file ->
            Regex("""ScrollView\([^)]*\)\.apply \{[^}]*fitsSystemWindows""").containsMatchIn(file.readText())
        }.toList()
        assertEquals(emptyList<Any>(), inLayouts + inCode)

        assertTrue("setContentView(page)" in source("SettingsActivity.kt"))
        assertTrue(Regex("""val page = framed\(""").containsMatchIn(source("SettingsActivity.kt")))
        assertTrue("return framed(scroll)" in source("trainer/KeyboardTrainerActivity.kt"))
        assertTrue("return framed(scroll)" in source("KeyboardSettingsActivity.kt"))
    }

    /** A guard switched on while the keyboard is open would be asked before the keyboard. */
    @Test
    fun backClosesTheKeyboardBeforeItAsksAboutUnsavedEntries() {
        val settings = source("SettingsActivity.kt")
        assertTrue("unsavedGuard.isEnabled = !keyboardShown && unsavedEntries().isNotEmpty()" in settings)
        val insets = settings.substringAfter("setOnApplyWindowInsetsListener(page) {").substringBefore("\n        }\n")
        val steps = listOf(
            "keyboardShown = insets.isVisible(WindowInsetsCompat.Type.ime())",
            "updateUnsavedGuard()",
            "ViewCompat.onApplyWindowInsets(v, insets)",
        ).map(insets::indexOf)
        assertTrue("$steps", steps.all { it >= 0 } && steps == steps.sorted())
        assertEquals("the guard's state is not a sign of unsaved entries", 1, Regex("""unsavedGuard\.isEnabled""").findAll(settings).count())
    }

    private fun source(path: String) = ServiceSource.main.resolve(path).readText()
}
