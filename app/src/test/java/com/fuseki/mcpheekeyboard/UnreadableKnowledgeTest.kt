package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.ConsistencyRule
import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.PersonalStyleBundle
import com.fuseki.mcpheekeyboard.knowledge.ReplaceableDatabase
import com.fuseki.mcpheekeyboard.knowledge.decodeOrNull
import com.fuseki.mcpheekeyboard.knowledge.unreadableNotice
import com.fuseki.mcpheekeyboard.knowledge.unreadableStatus
import com.fuseki.mcpheekeyboard.telemetry.DamagedDatabaseKeeper
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Saved words and rules that cannot be read stay on the phone and are named; typing and saving go on. */
class UnreadableKnowledgeTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var clock = 1L
    private val keeper = DamagedDatabaseKeeper { clock++ }
    private val file by lazy { folder.root.resolve("words.db") }

    /** What a store holds in memory, and how often it read the whole file. */
    private var words = emptyList<String>()
    private var wholeReads = 0
    private val database = ReplaceableDatabase(keeper) {
        words = rows()
        wholeReads++
    }

    /** As with Android's SQLite, damage closes the database, and the failure need not name it. */
    private fun rows(): List<String> {
        if (!file.exists()) file.writeText("")
        val text = file.readText()
        if (DAMAGE in text) {
            keeper.setAside(file)
            error("attempt to re-open an already-closed object")
        }
        return text.lines().filter { it.isNotEmpty() }
    }

    private fun save(word: String) = database.work {
        file.writeText((rows() + word).joinToString("\n"))
        words = rows()
    }

    private fun kept() = DamagedDatabaseKeeper.kept(file).map { it.readText() }

    @Test
    fun wordsDamagedBeforeTheStartStayInTheirFileAndSavingGoesOn() {
        file.writeText("zorbly\n$DAMAGE")
        database.work { }
        assertEquals(emptyList<String>(), words)
        save("quimby")
        assertEquals(listOf("quimby"), words)
        assertEquals("quimby", file.readText())
        assertEquals(listOf("zorbly\n$DAMAGE"), kept())
    }

    @Test
    fun aSaveThatFindsTheDamageIsDoneInTheNewFile() {
        save("zorbly")
        file.appendText("\n$DAMAGE")
        save("quimby")
        assertEquals(listOf("quimby"), words)
        assertEquals("quimby", file.readText())
        assertEquals(listOf("zorbly\n$DAMAGE"), kept())
    }

    @Test
    fun theWholeFileIsReadOnceAndTheNewOneAgain() {
        save("zorbly")
        save("quimby")
        assertEquals(1, wholeReads)
        file.appendText("\n$DAMAGE")
        save("blint")
        save("crome")
        assertEquals(2, wholeReads)
        assertEquals(listOf("blint", "crome"), words)
    }

    /** Android opens a new file by itself when it finds the damage on opening, and nothing fails. */
    @Test
    fun aFileReplacedOnOpeningIsReadOnce() {
        file.writeText(DAMAGE)
        var reads = 0
        val opened = ReplaceableDatabase(keeper) { if (reads++ == 0) keeper.setAside(file) }
        opened.work { }
        opened.work { }
        assertEquals(1, reads)
    }

    /** On a full phone the file cannot be opened. The keyboard starts all the same, and takes the words up later. */
    @Test
    fun aRefusedOpeningIsSaidAndTheNextOneReadsAll() {
        var full = true
        var reads = 0
        val refused = ReplaceableDatabase(keeper) { if (full) throw IOException("no space") else reads++ }
        refused.open()
        assertEquals("IOException", refused.unopened)
        assertEquals(
            "Saved words not in use: IOException",
            unreadableNotice(refused.unopened, fileReplaced = false, PersonalKnowledgeSnapshot()),
        )
        full = false
        refused.open()
        assertNull(refused.unopened)
        refused.open()
        assertEquals("read once", 1, reads)
    }

    @Test
    fun anOpeningThatFailsForAnotherReasonIsNotHidden() {
        val broken = ReplaceableDatabase(keeper) { error("no such column") }
        assertEquals("no such column", runCatching { broken.open() }.exceptionOrNull()?.message)
    }

    @Test
    fun anyOtherFailureGoesThroughAndTheTaskIsNotRepeated() {
        save("zorbly")
        var runs = 0
        val result = runCatching {
            database.work {
                runs++
                error("storage is full")
            }
        }
        assertEquals("storage is full", result.exceptionOrNull()?.message)
        assertEquals(1, runs)
        assertEquals("zorbly", file.readText())
        assertEquals(emptyList<String>(), kept())
    }

    @Test
    fun damageInTheNewFileTooIsAFailureAndNotALoop() {
        var runs = 0
        val result = runCatching {
            database.work {
                file.writeText("$DAMAGE ${++runs}")
                rows()
            }
        }
        assertTrue(result.isFailure)
        assertEquals(listOf("$DAMAGE 1", "$DAMAGE 2"), kept())
    }

    @Test
    fun aStoredListThatCannotBeReadIsNotTakenForAnEmptyOne() {
        fun read(raw: String) = Json.decodeOrNull<List<String>>(raw)
        assertEquals(listOf("grey", "gray"), read("""["grey","gray"]"""))
        assertEquals(emptyList<String>(), read("[]"))
        for (raw in listOf("", """["grey","gr""", "grey,gray", """{"grey":"gray"}""")) assertNull(raw, read(raw))
    }

    /** Read as a rule without words it was invalid, and no other rule or shorthand could be saved any more. */
    @Test
    fun aRuleThatCannotBeReadDoesNotKeepOthersFromBeingSaved() {
        val readable = ConsistencyRule(id = "cr_1", name = "colour", forms = listOf("color", "colour"))
        val withoutWords = ConsistencyRule(id = "cr_2", name = "grey-gray", forms = emptyList())
        assertFalse(PersonalFormIndex.validate(PersonalStyleBundle(consistencyRules = listOf(readable, withoutWords))).valid)
        val snapshot = PersonalKnowledgeSnapshot(
            consistencyRules = listOf(readable),
            unreadableRules = mapOf("cr_2" to "grey-gray"),
        )
        assertTrue(PersonalFormIndex.validate(snapshot.toStyleBundle()).valid)
    }

    @Test
    fun theOwnerReadsWhatIsUnreadableAndWhatBecameOfIt() {
        val fine = PersonalKnowledgeSnapshot(customWords = mapOf("zorbly" to "Zorbly"))
        assertNull(unreadableNotice(unopened = null, fileReplaced = false, fine))
        assertEquals(emptyList<String>(), unreadableStatus(emptyList(), fine))

        val damaged = folder.newFile("words.damaged-7.db").apply { writeBytes(ByteArray(3 * 1024)) }
        assertEquals("Saved words damaged: old file kept, new one in use", unreadableNotice(unopened = null, fileReplaced = true, fine))
        assertEquals(listOf("Damaged word database kept: words.damaged-7.db (3 KB)"), unreadableStatus(listOf(damaged), fine))

        val inPart = fine.copy(
            unreadableRules = mapOf("cr_2" to "grey-gray"),
            unreadableOldLists = listOf("ignored words"),
        )
        val entries = "Cannot be read, but kept: rule \"grey-gray\", old list of ignored words"
        assertEquals(entries, unreadableNotice(unopened = null, fileReplaced = false, inPart))
        assertEquals(listOf(entries), unreadableStatus(emptyList(), inPart))
    }

    @Test
    fun theStoreKeepsADamagedFileAndTakesNothingUnreadableForEmpty() {
        val store = source("knowledge/PersonalKnowledgeStore.kt")
        assertTrue("SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION, damaged)" in store)
        assertTrue("open()" in store.body("    init {"))
        assertTrue("database.open()" in store.body("    private fun open("))
        assertTrue("database.work" in store.body("    private fun mutateLocked("))
        assertEquals(emptyList<String>(), Regex("""decodeFromString\S*""").findAll(store).map { it.value }.toList())
    }

    @Test
    fun theKeyboardAndSettingsShowIt() {
        assertTrue("takeNotice()?.let(::reportNotice)" in source("KeyboardService.kt").body("    override fun onStartInputView("))
        val settings = source("SettingsActivity.kt")
        assertTrue("unreadableLines()" in settings.body("    private fun renderRuntimeStates("))
        assertTrue("snap.unreadableRules" in settings.body("    private fun showPersonalStyleGuideDialog("))
        assertTrue("snap.unreadableRules" in settings.body("    private fun showRemoveStyleRuleDialog("))
    }

    private fun source(path: String): String =
        listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/fuseki/mcpheekeyboard/$path").readText()

    /** The class member that starts with [start], up to its closing brace. */
    private fun String.body(start: String): String {
        val from = indexOf("\n$start")
        check(from >= 0) { start }
        return substring(from, indexOf("\n    }\n", from))
    }

    private companion object {
        const val DAMAGE = "damaged page"
    }
}
