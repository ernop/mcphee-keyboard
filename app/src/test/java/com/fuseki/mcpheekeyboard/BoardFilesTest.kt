package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.PrefsStore.QwertyDesign
import com.fuseki.mcpheekeyboard.board.BoardFile
import com.fuseki.mcpheekeyboard.board.BoardFiles
import com.fuseki.mcpheekeyboard.board.FreeBoard
import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.NoSuchFileException

/** The boards from files are layouts like the built-in ones, in one list with them. */
class BoardFilesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private lateinit var folder: File

    @Before
    fun open() {
        folder = File(temporary.root, "boards")
        BoardFiles.open(folder)
    }

    /** The list is one for the whole process: other tests see only the built-in layouts again. */
    @After
    fun leave() = BoardFiles.open(File(temporary.root, "none"))

    private val ten = TestBoards.ofFile("voronoi_10_a")

    /** What a start of the app finds in the folder. */
    private fun readAgain() {
        BoardFiles.open(File(temporary.root, "none"))
        assertEquals(QwertyDesign.BUILT_IN, QwertyDesign.entries)
        BoardFiles.open(folder)
    }

    @Test
    fun aBoardThatIsAddedIsALayoutUntilItIsRemoved() {
        assertEquals(21, QwertyDesign.entries.size)
        assertNull(QwertyDesign.findByIdOrNull(ten.id))
        BoardFiles.add(ten)
        for (start in listOf(false, true)) {
            if (start) readAgain()
            val design = checkNotNull(QwertyDesign.findByIdOrNull(ten.id))
            assertEquals(QwertyDesign.BUILT_IN + design, QwertyDesign.entries)
            assertEquals(ten, design.board)
            assertEquals(listOf(listOf("ol", "tm", "uhd")), KeyboardLayout.QWERTY.getRows(false, design).map { row -> row.map { it.label }.filter { it in setOf("uhd", "tm", "ol") }.sorted() })
            assertEquals(ten.geometryId, KeyboardLayout.geometryId(design))
            assertEquals(listOf(ten.geometryId), KeyboardLayout.recordedGeometryIds(design))
        }
        BoardFiles.remove(ten.id)
        assertEquals(QwertyDesign.BUILT_IN, QwertyDesign.entries)
        readAgain()
        assertEquals(QwertyDesign.BUILT_IN, QwertyDesign.entries)
        assertThrows(NoSuchFileException::class.java) { BoardFiles.remove(ten.id) }
    }

    @Test
    fun aBoardWithTheSameIdTakesThePlaceOfTheOldOne() {
        BoardFiles.add(ten)
        val before = QwertyDesign.entries.last()
        val moved = TestBoards.read(TestBoards.text("voronoi_10_a").replace("0.5243", "0.5"))
        BoardFiles.add(moved)
        val after = QwertyDesign.entries.last()
        assertEquals(22, QwertyDesign.entries.size)
        assertEquals(before.id, after.id)
        // Whoever holds the old one sees that the layout has changed, although it is called the same.
        assertNotEquals(before, after)
        assertNotEquals(KeyboardLayout.geometryId(before), KeyboardLayout.geometryId(after))
        assertNotEquals(KeyboardLayout.computeKeyGeometry(before), KeyboardLayout.computeKeyGeometry(after))
        assertEquals(listOf("${ten.id}.json"), folder.list()!!.toList())
        BoardFiles.add(moved)
        assertEquals(after, QwertyDesign.entries.last())
    }

    @Test
    fun theyFollowTheBuiltInLayoutsByName() {
        for (id in listOf("voronoi_12", "voronoi_8", "voronoi_10_b")) BoardFiles.add(TestBoards.ofFile(id))
        BoardFiles.add(TestBoards.circle.copy(name = "a circle"))
        assertEquals(listOf("circle", "voronoi_10_b", "voronoi_12", "voronoi_8"), QwertyDesign.entries.drop(21).map { it.id })
    }

    /** A file that was damaged on the phone, or put there in another way, stays until the user removes it. */
    @Test
    fun aFileThatIsNoBoardIsNamedWithItsFault() {
        BoardFiles.add(ten)
        File(folder, "broken.json").writeText(BoardFile.write(ten).dropLast(40))
        File(folder, "other_name.json").writeText(BoardFile.write(ten))
        File(folder, "${ten.id}.json.new").writeText("{")
        readAgain()
        assertEquals(listOf(ten.id), BoardFiles.designs.map { it.id })
        assertEquals(listOf("broken", "other_name"), BoardFiles.unreadable.map { it.id })
        assertTrue(BoardFiles.unreadable[0].why, BoardFiles.unreadable[0].why.startsWith("Line "))
        assertEquals("The file holds the board \"voronoi_10_a\".", BoardFiles.unreadable[1].why)
        for (file in BoardFiles.unreadable) BoardFiles.remove(file.id)
        assertEquals(emptyList<BoardFiles.Unreadable>(), BoardFiles.unreadable)
    }

    @Test
    fun aBoardThatCouldNotBeReadAgainIsNotKept() {
        for (board in listOf(ten.copy(id = "qwerty_classic"), ten.copy(id = "../ten"), ten.copy(name = ""), ten.copy(height = 1.0))) {
            assertThrows(IllegalStateException::class.java) { BoardFiles.add(board) }
        }
        assertEquals(QwertyDesign.BUILT_IN, QwertyDesign.entries)
        assertNull(folder.list())
    }

    @Test
    fun whatIsSaidAboutABoardFromAFileIsTrue() {
        BoardFiles.add(ten)
        val design = QwertyDesign.entries.last()
        assertEquals("V10A: Voronoi 10 A (10 keys, no rows)", design.label)
        assertEquals(10, design.letterKeyCount)
        assertEquals(
            "10 keys \u00b7 no rows \u00b7 from a file \u00b7 4.3 key heights \u00b7 Merged: pykq uhd ol tm svz igwj ec afx rb",
            KeyboardChangerState.detailsLine(design),
        )
        // Whole words are swiped along rows only, and an arrow row above the keys is needed where a board has no arrows.
        assertEquals(listOf(false, false), listOf(design.supportsQwertySwipe, design.hasTopLevelNav))
        val arrows = listOf("left", "right", "up", "down").mapIndexed { i, what -> FreeBoard.Key(0.03 + 0.05 * i, 0.05, does = what) }
        BoardFiles.add(TestBoards.board("arrows", ten.height, ten.keys + arrows))
        assertTrue(QwertyDesign.findByIdOrNull("arrows")!!.hasTopLevelNav)
        assertEquals(listOf(PrefsStore.LayoutFamily.FREE), QwertyDesign.entries.drop(21).map { it.family }.distinct())
        assertNotNull(KeyboardChangerState.labSectionsByFamily().single { it.first == PrefsStore.LayoutFamily.FREE })
    }

    @Test
    fun reloadPicksUpFilesAddedExternallyAndDockShowsCustomBoards() {
        val text = BoardFile.write(ten)
        folder.mkdirs()
        File(folder, "${ten.id}.json").writeText(text)
        assertTrue("not seen before reload", BoardFiles.designs.isEmpty())

        BoardFiles.reload()
        assertEquals(listOf(ten.id), BoardFiles.designs.map { it.id })
        val custom = KeyboardChangerState.customDesigns()
        assertEquals(listOf(ten.id), custom.map { it.id })

        val snap = KeyboardChangerState.Snapshot(
            design = QwertyDesign.QWERTY_NAV,
            previousDesign = null,
            pinnedDesigns = KeyboardChangerState.activeDesigns(),
        )
        assertTrue("Saved custom boards appear in the KB quick-switch dock", custom.single() in snap.dockDesigns)
    }
}
