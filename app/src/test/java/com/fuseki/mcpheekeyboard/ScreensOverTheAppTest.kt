package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A screen that the keyboard opens over the app he types in closes to that app. The app's own task can hold Settings,
 * left open in the background, and a screen opened into that task closes to them.
 */
class ScreensOverTheAppTest {

    private val service = ServiceSource.main.resolve("KeyboardService.kt").readText()

    private val manifest: Map<String, Element> by lazy {
        val file = ServiceSource.main.resolve("../../../../AndroidManifest.xml").canonicalFile
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("activity")
        (0 until nodes.length).map { nodes.item(it) as Element }
            .associateBy { it.getAttribute("android:name").substringAfterLast('.') }
    }

    private fun attribute(screen: String, name: String) = manifest.getValue(screen).getAttribute("android:$name")

    @Test
    fun aScreenOpenedFromTheKeyboardHasATaskOfItsOwn() {
        val opened = Regex("""Intent\(this, (\w+)::class\.java\)""").findAll(service).map { it.groupValues[1] }.toSet()
        val overTheApp = Regex("""openOverTheApp\(\s*Intent\(this, (\w+)::class\.java\)""").findAll(service)
            .map { it.groupValues[1] }.toSet()
        assertEquals(
            setOf("HandwritingOutputActivity", "ClipboardHistoryActivity", "KeyboardTrainerActivity", "KeyboardSettingsActivity"),
            overTheApp,
        )
        assertEquals(setOf("SettingsActivity", "WritingComposerActivity"), opened - overTheApp)
        assertTrue(
            "startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))" in
                ServiceSource.function("openOverTheApp"),
        )
        // Such a task is over with its screen: no card for each of them stays in the list of open apps.
        for (screen in overTheApp) assertEquals(screen, "true", attribute(screen, "autoRemoveFromRecents"))
        // The Writer keeps one draft, so it is one screen, in a task named for it.
        assertEquals("singleTask", attribute("WritingComposerActivity", "launchMode"))
        assertTrue(attribute("WritingComposerActivity", "taskAffinity").isNotEmpty())
    }

    /** With a second Settings screen above the first, Back would show the first. */
    @Test
    fun settingsAreOneScreenThatGoesToTheAskedPart() {
        assertEquals("singleTop", attribute("SettingsActivity", "launchMode"))
        val settings = ServiceSource.main.resolve("SettingsActivity.kt").readText()
        for (start in listOf("override fun onCreate(", "override fun onNewIntent(")) {
            assertTrue(start, "showRequestedSection()" in settings.substringAfter(start).substringBefore("\n    }\n"))
        }
    }
}
