package com.fuseki.mcpheekeyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** The setting "Letters while typing": whether the letters on the screen follow the word. */
class LettersWhileTypingSettingTest {

    /** An app whose preferences are in memory. */
    private class Memory : ContextWrapper(null) {
        val stored = HashMap<String, Any?>()

        override fun getApplicationContext(): Context = this
        override fun createDeviceProtectedStorageContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = preferences

        private val preferences: SharedPreferences = standIn { name, args ->
            when (name) {
                "edit" -> editor()
                "contains" -> args[0] in stored
                else -> stored[args[0]] ?: args[1]
            }
        }

        private fun editor(): SharedPreferences.Editor {
            lateinit var editor: SharedPreferences.Editor
            editor = standIn { name, args ->
                if (name.startsWith("put")) stored[args[0] as String] = args[1]
                if (name == "remove") stored.remove(args[0])
                editor.takeIf { args.isNotEmpty() }
            }
            return editor
        }

        private inline fun <reified T> standIn(crossinline answer: (String, Array<out Any?>) -> Any?): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> answer(method.name, args.orEmpty()) } as T
    }

    @Test
    fun boardsWithSeveralLettersPerKeyAndThoseWithOneHaveEachTheirOwn() {
        val prefs = PrefsStore(Memory())
        fun both() = listOf(true, false).map(prefs::lettersFollow)
        assertEquals("the letters of keys with several are no text, those of the others are as typed", listOf(true, false), both())
        prefs.setLettersFollow(withMergedKeys = false, follow = true)
        assertEquals(listOf(true, true), both())
        prefs.setLettersFollow(withMergedKeys = true, follow = false)
        assertEquals(listOf(false, true), both())
    }

    /** With one letter per key a wide board is touched exactly enough to be taken at its word. */
    @Test
    fun itHoldsForTheBoardInUse() {
        val follow = ServiceSource.function("lettersFollow")
        assertTrue("val hasMergedKeys = board.hasMergedKeys" in follow)
        assertTrue("return prefsStore.lettersFollow(hasMergedKeys) && (hasMergedKeys || !isWide)" in follow)
        assertTrue("lettersFollow = lettersFollow()" in ServiceSource.function("wordRules"))
        val settingsWindow = ServiceSource.main.resolve("KeyboardSettingsActivity.kt").readText()
        assertTrue("the settings window switches the one for the layout chosen", "prefsStore.setLettersFollow(withMergedKeys = merged, follow = checked)" in settingsWindow)
        assertTrue("val merged = KeyboardLayout.computeKeyGeometry(prefsStore.qwertyDesign).hasMergedKeys" in settingsWindow)
    }
}
