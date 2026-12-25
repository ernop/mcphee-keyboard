package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.PrefsStore.QwertyDesign
import com.fuseki.mcpheekeyboard.board.BoardFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A board from a file is chosen, kept and left like every other layout. */
class ChosenBoardTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private lateinit var phone: FakePhone
    private val board = TestBoards.ofFile("voronoi_12")
    private val file: File get() = File(temporary.root, "boards/voronoi_12.json")

    @Before
    fun phone() {
        phone = FakePhone(temporary.root)
    }

    @After
    fun leave() = BoardFiles.open(File(temporary.root, "none"))

    private fun start(): PrefsStore {
        BoardFiles.open(File(temporary.root, "none"))
        return PrefsStore(phone)
    }

    /** [board] chosen on a phone that has it. */
    private fun chosen(): PrefsStore = start().apply {
        addBoard(board)
        qwertyDesign = QwertyDesign.of(board)
    }

    @Test
    fun aChosenBoardIsThereAfterEveryStart() {
        assertEquals(board, chosen().qwertyDesign.board)
        val store = start()
        assertEquals(board, store.qwertyDesign.board)
        assertNull(store.pendingLayoutNotice)
        store.qwertyDesign = QwertyDesign.QWERTY_NAV
        assertEquals(board, start().previousQwertyDesign?.board)
        store.togglePinned(QwertyDesign.of(board))
        assertTrue(start().isPinned(QwertyDesign.of(board)))
    }

    /** Losing the file is said once, and the board is not chosen again behind the user's back when a file comes back. */
    @Test
    fun aBoardWhoseFileIsGoneMakesRoomForTheDefaultLayout() {
        chosen()
        assertTrue(file.delete())
        val store = start()
        assertEquals(QwertyDesign.COMPACT_16_ASTRA, store.qwertyDesign)
        assertEquals("The file of the board 'voronoi_12' is gone; using C16A Astra", store.pendingLayoutNotice)
        store.pendingLayoutNotice = null
        assertNull(start().pendingLayoutNotice)
        store.addBoard(board)
        assertEquals(QwertyDesign.COMPACT_16_ASTRA, start().qwertyDesign)
    }

    @Test
    fun aDamagedFileIsNotCalledGone() {
        chosen()
        file.writeText(file.readText().drop(1))
        assertEquals("The file of the board 'voronoi_12' cannot be read; using C16A Astra", start().pendingLayoutNotice)
        assertEquals(listOf("voronoi_12"), BoardFiles.unreadable.map { it.id })
    }

    /** The keyboard is open while a board comes in or goes: it hears of it like of every other setting. */
    @Test
    fun whoeverListensToTheSettingsHearsOfEveryChangeOfTheBoards() {
        val store = chosen()
        val seen = ArrayList<QwertyDesign>()
        phone.settings.registerOnSharedPreferenceChangeListener { _, _ -> if (seen.lastOrNull() != store.qwertyDesign) seen += store.qwertyDesign }
        val before = store.qwertyDesign
        val moved = TestBoards.read(TestBoards.text("voronoi_12").replace("0.5923", "0.58"))
        assertNotEquals(board, moved)
        store.addBoard(moved)
        assertEquals(listOf(moved), seen.map { it.board })
        assertNotEquals(before, seen.last())
        store.removeBoard(moved.id)
        assertEquals(QwertyDesign.COMPACT_16_ASTRA, seen.last())
        assertEquals("The file of the board 'voronoi_12' is gone; using C16A Astra", store.pendingLayoutNotice)
        val count = phone.settings.stored["boards_changed"]
        store.addBoard(TestBoards.circle)
        assertNotEquals(count, phone.settings.stored["boards_changed"])
        assertEquals(QwertyDesign.COMPACT_16_ASTRA, store.qwertyDesign)
    }

    @Test
    fun theNoticeOfARetiredLayoutIsTheSameAsBefore() {
        phone.settings.stored["qwerty_design"] = "r4_kalq"
        assertEquals("Layout 'r4_kalq' was retired; using C16A Astra", start().pendingLayoutNotice)
        phone.settings.stored.clear()
        phone.settings.stored["qwerty_design"] = "c16_astra_c"
        assertNull(start().pendingLayoutNotice)
        assertEquals("compact_16_astra", phone.settings.stored["qwerty_design"])
    }
}
