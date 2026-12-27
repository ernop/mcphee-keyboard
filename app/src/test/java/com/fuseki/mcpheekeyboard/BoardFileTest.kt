package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.board.BoardCells
import com.fuseki.mcpheekeyboard.board.BoardFile
import com.fuseki.mcpheekeyboard.board.BoardGeometry
import com.fuseki.mcpheekeyboard.board.BoardReading
import com.fuseki.mcpheekeyboard.board.FreeBoard
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.KeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.random.Random

/** The file of a board whose keys stand anywhere (docs/FREE-BOARDS.md): anybody can send one by a link. */
class BoardFileTest {
    private val file = TestBoards.text("voronoi_10_a")

    private fun refusal(text: String): String = when (val reading = BoardFile.read(text)) {
        is BoardReading.Good -> throw AssertionError("taken: ${text.take(300)}")
        is BoardReading.Refused -> reading.why
    }

    /** [file] with something else in the place of [what], which has to be there. */
    private fun with(what: String, instead: String): String {
        assertTrue(what, what in file)
        return file.replaceFirst(what, instead)
    }

    @Test
    fun theExampleOfTheDocumentIsABoard() {
        val document = Files.readString(Path.of("../docs/FREE-BOARDS.md"))
        val example = document.substringAfter("```json\n").substringBefore("```")
        val board = TestBoards.read(example)
        assertEquals(listOf("free_example", "Example", "EX"), listOf(board.id, board.name, board.code))
    }

    @Test
    fun aFileSaysWhatStandsWhere() {
        val board = TestBoards.ofFile("voronoi_10_a")
        assertEquals(listOf("voronoi_10_a", "Voronoi 10 A", "V10A", 4.3), listOf(board.id, board.name, board.code, board.height))
        assertEquals(board.keys.map { it.y }.sorted(), board.keys.map { it.y })
        val space = board.keys.single { it.does == "space" }
        assertEquals(KeyCode.SPACE, space.def.code)
        assertTrue(space.room > 0)
        val e = board.keys.single { 'e' in it.letters }
        assertEquals("ec", e.def.mergedChars)
        assertEquals('e'.code, e.def.code)
        val stop = board.keys.single { it.types == "." }
        assertEquals("?!,;:-/", stop.def.longPressChars)
        assertEquals(26, board.keys.sumOf { it.letters.length })
    }

    @Test
    fun aBoardIsReadAsItWasWritten() {
        for (board in TestBoards.all) assertEquals(board, TestBoards.read(BoardFile.write(board)))
        val names = TestBoards.ofFile("voronoi_8").copy(name = "Größe \"8\" \\ 🙂")
        assertEquals(names, TestBoards.read(BoardFile.write(names)))
        val escaped = with("\"Voronoi 10 A\"", "\"\\u0056\\u006fronoi\\t10\\/\\\\\"")
        assertEquals("The name \"Voronoi\uFFFD10/\\\" has characters that cannot be seen.", refusal(escaped))
        assertEquals("Voronoi 10/\\", TestBoards.read(escaped.replace("\\t", " ")).name)
    }

    /** Presses are recorded under it: the same keys in the same places have the same one for ever. */
    @Test
    fun theGeometryIdNamesTheKeysAndNothingElse() {
        assertEquals(
            listOf("voronoi_8 b1:5816fce69536be38", "voronoi_10_a b1:3a59c2fd7b375f88", "voronoi_10_b b1:775fc4a04cc9946e", "voronoi_12 b1:a2bbf229abd6d4d2"),
            TestBoards.FILES.map { "$it ${TestBoards.ofFile(it).geometryId}" },
        )
        val id = TestBoards.read(file).geometryId
        val lines = file.trim().lines()
        val keys = lines.drop(2).dropLast(1).map { it.trim().removeSuffix(",") }
        val turnedRound = (lines.take(2) + keys.reversed().joinToString(",\n") + lines.last()).joinToString("\n")
        for (same in listOf(
            with("\"voronoi_10_a\"", "\"another\""), with("\"Voronoi 10 A\"", "\"Another\""), with("\"V10A\"", "\"A\""),
            with("4.3", "4.30"), file.replace(" ", ""), turnedRound,
        )) assertEquals(same, id, TestBoards.read(same).geometryId)
        for (other in listOf(
            with("4.3", "4.31"), with("0.524", "0.525"), with("\"ec\"", "\"ce\""), with("\"room\": 25", "\"room\": 24"),
            with("\"room\": 25", "\"room\": 0"), with("?!,", "!?,"), with("forward_delete", "word_left"),
        )) assertNotEquals(other, id, TestBoards.read(other).geometryId)
    }

    @Test
    fun whatIsWrongWithAFileIsSaid() {
        val space = file.lines().single { "\"space\"" in it }.trim().removeSuffix(",")
        for ((text, why) in listOf(
            "" to "Line 1: a { is missing.",
            "[]" to "Line 1: a { is missing.",
            "{}" to "The board has no \"format\".",
            file.dropLast(4) to "Line 21: a comma or ] is missing after a key.",
            "$file{}" to "Line 22: something follows after the end of the board.",
            with("\"format\": 1", "\"format\": 2") to "The file has format 2. This version of the keyboard reads format 1.",
            with("\"format\": 1", "\"format\": \"1\"") to "Line 1: \"format\" is not a number.",
            with("\"format\": 1, ", "") to "The board has no \"format\".",
            with("\"height\": 4.3", "\"width\": 4.3") to "Line 1: a board has no field \"width\".",
            with(", \"height\": 4.3", "") to "The board has no \"height\".",
            with("\"code\"", "\"id\"") to "Line 1: \"id\" is there twice.",
            with("\"does\": \"space\"", "\"does\": \"space\", \"does\": \"shift\"") to "Line 13: \"does\" is there twice.",
            with("\"does\": \"space\"", "\"does\": \"space\", \"colour\": \"red\"") to "Line 13: a key has no field \"colour\".",
            with("\"does\": \"space\"", "\"does\": \"space\", \"types\": \"_\"") to "Key 11 has \"does\" and \"types\". A key has one of them.",
            with("\"does\": \"space\", ", "") to "Key 11 has none of \"letters\", \"does\" and \"types\".",
            with("{\"x\": 0.5243, ", "{") to "Key 11 has no \"x\".",
            with("\"y\": 1.851, ", "") to "Key 11 has no \"y\".",
            with("\"does\": \"space\"", "\"does\": \"fly\"") to "No key can do \"fly\". A key can do ${FreeBoard.FUNCTIONS.keys.joinToString(", ")}.",
            with("\"does\": \"space\"", "\"does\": \"\"") to "Line 13: \"does\" is empty.",
            with("$space,", "") to "No key does \"space\".",
            with("\"does\": \"shift\"", "\"does\": \"home\"") to "No key does \"shift\".",
            with("\"ec\"", "\"e\"") to "The letter c is on no key.",
            with("\"ec\"", "\"eck\"") to "The letter k is there 2 times.",
            with("\"ec\"", "\"ecc\"") to "The letter c is there 2 times.",
            with("\"ec\"", "\"Ec\"") to "The letters \"Ec\" are not all small letters from a to z.",
            with("\"ec\"", "\"ec\", \"long\": \"é\"") to "The key \"ec\" has \"long\". A key with several letters offers its letters.",
            with("\"does\": \"space\"", "\"does\": \"space\", \"long\": \"_\"") to "The key space has \"long\". Only keys that type something offer characters.",
            with("\"types\": \".\"", "\"types\": \"...\"") to "\"types\" is \"...\". It has to be one character that can be seen.",
            with("\"types\": \".\"", "\"types\": \" \"") to "\"types\" is \" \". It has to be one character that can be seen.",
            with("\"types\": \".\"", "\"types\": \"E\"") to "A key types the letter E. Letters belong into \"letters\".",
            with("?!,;", "?! ,;") to "\"long\" of the key \".\" has characters that cannot be shown one by one.",
            with("\"id\": \"voronoi_10_a\"", "\"id\": \"../secret\"") to "The id \"../secret\" does not consist of the letters a to z, digits and _.",
            with("\"id\": \"voronoi_10_a\"", "\"id\": \"\"") to "The id \"\" does not consist of the letters a to z, digits and _.",
            with("\"id\": \"voronoi_10_a\"", "\"id\": \"qwerty_classic\"") to "The id \"qwerty_classic\" belongs to a layout of the app, or did so earlier.",
            with("\"id\": \"voronoi_10_a\"", "\"id\": \"c16_astra_c\"") to "The id \"c16_astra_c\" belongs to a layout of the app, or did so earlier.",
            with("\"id\": \"voronoi_10_a\"", "\"id\": \"r4_kalq\"") to "The id \"r4_kalq\" belongs to a layout of the app, or did so earlier.",
            with("\"Voronoi 10 A\"", "\" \"") to "The name is empty.",
            with("\"V10A\"", "\"V10ABC\"") to "The code has 6 characters. There is room for 5.",
            with("4.3", "0") to "The height of the board is 0. It has to be more than 0 key heights.",
            with("4.3", "12.5") to "The board is 12.5 key heights high. Up to 10 leave room on the screen for what is written.",
            with("0.5243", "1.01") to "The key space is outside the board: its x is 1.01, and the board goes from 0 to 1.",
            with("1.851", "4.35") to "The key space is outside the board: its y is 4.35, and the board goes from 0 to 4.3.",
            with("1.851", "-0.1") to "The key space is outside the board: its y is -0.1, and the board goes from 0 to 4.3.",
            with("\"room\": 25", "\"room\": -2000") to "The room of the key space is -2000. From 1994 on more room changes nothing.",
            with("0.5243", "1e999") to "Line 13: \"x\" is 1e999, which is too large.",
            with("0.5243", "NaN") to "Line 13: \"x\" is not a number.",
            with("0.5243", "00.5") to "Line 13: \"x\" is not a number.",
            with("0.5243", ".5") to "Line 13: \"x\" is not a number.",
            with("0.5243", "[0.5]") to "Line 13: \"x\" is not a number.",
        )) assertEquals(text.take(400), why, refusal(text))
        val beside = with("\"room\": 25}", "\"room\": 25}, {\"x\": 0.53, \"y\": 1.9, \"does\": \"nav\"}")
        assertEquals("The points of the key space and the key nav are nearer to each other than a tenth of a key height.", refusal(beside))
        TestBoards.read(beside.replace("1.9,", "1.96,"))
    }

    /** Refused without a crash and without a long wait. */
    @Test(timeout = 20_000)
    fun hostileFilesAreRefused() {
        val key = "{\"x\": 0.1, \"y\": 0.1, \"does\": \"nav\"}"
        val many = file.replace("\"keys\": [", "\"keys\": [" + "$key,".repeat(10_000))
        assertTrue(refusal(many), refusal(many).contains("too large") || refusal(many).contains("at most"))
        for (text in listOf(
            "[".repeat(1_000_000), "{\"keys\":".repeat(200_000), "{\"keys\":[".repeat(200_000), file.replace("0.5243", "[".repeat(500_000)),
            with("Voronoi 10 A", "A".repeat(1_000_000)), with("voronoi_10_a", "a".repeat(1_000_000)), with("?!,", "?".repeat(1_000_000)),
            with("4.3", "9".repeat(1_000_000)), with("\"ec\"", "\"${"ec".repeat(500_000)}\""),
            "\u0000".repeat(1_000_000), "\uFEFF$file", with("Voronoi", "\\uD800"), with("Voronoi", "\u202Eabc"), file.replace("\n", "\u2028"),
        )) assertTrue(text.take(60), refusal(text).length < 700)
        assertEquals("The name has 41 characters. There is room for 40.", refusal(with("Voronoi 10 A", "A".repeat(41))))
        assertEquals("\"long\" of the key \".\" has 24 characters. A row across the screen has room for 18 that a finger can hit.", refusal(with("?!,", "?".repeat(20))))
        assertTrue(refusal(with("Voronoi 10 A", "A".repeat(1_000_000))).contains("too large"))
    }

    /** Whatever is changed in a file by accident or on purpose: it is refused, or its board can be drawn, typed on and written again. */
    @Test
    fun aDamagedFileIsRefusedOrIsAWholeBoard() {
        val random = Random(1)
        val pieces = listOf("0", "1", "9", ".", "-", "e", "\"", ",", ":", "{", "}", "[", "]", "\\", " ", "\n", "a", "space", "room", "null", "\u0301", "1e9")
        var taken = 0
        repeat(20_000) { round ->
            var text = TestBoards.text(TestBoards.FILES[round % TestBoards.FILES.size])
            repeat(random.nextInt(1, 4)) {
                val at = random.nextInt(text.length)
                text = when (random.nextInt(4)) {
                    0 -> text.removeRange(at, minOf(text.length, at + random.nextInt(1, 30)))
                    1 -> text.take(at) + pieces.random(random) + text.drop(at)
                    2 -> text.replaceRange(at, at + 1, pieces.random(random))
                    else -> text.take(at) + text.drop(random.nextInt(text.length)).take(random.nextInt(60)) + text.drop(at)
                }
            }
            val board = when (val reading = BoardFile.read(text)) {
                is BoardReading.Good -> reading.board
                is BoardReading.Refused -> return@repeat assertTrue(reading.why, reading.why.endsWith('.'))
            }
            taken++
            assertEquals(board, TestBoards.read(BoardFile.write(board)))
            assertEveryPointIsItsOwn(board)
            BoardGeometry.of(board)
        }
        assertTrue("$taken", taken in 200..15_000)
    }

    private fun assertEveryPointIsItsOwn(board: FreeBoard) {
        val cells = BoardCells(board, listOf(board.row), List(26) { Aim.PAINTED }, width = 1000.0, keyHeight = 160.0)
        assertTrue(cells.borders.middlesHold)
        assertEquals(board.keys.size, cells.cells(11f, 25f).size)
        for ((c, key) in board.keys.withIndex()) assertEquals(0 to c, cells.keyAt(key.x * 1000, key.y * 160))
    }

    /** As many keys as a file may have, in a line that winds over the whole board, each held off by the next: the most work there is. */
    @Test(timeout = 20_000)
    fun theFullestBoardIsDrawnInTime() {
        val keys = List(BoardFile.mostKeys(BoardFile.HIGHEST)) { i ->
            val row = i / 66
            val at = i % 66
            Triple(0.01 + 0.0148 * if (row % 2 == 0) at else 65 - at, 0.05 + 0.32 * row, i)
        }.map { (x, y, i) ->
            when (i) {
                in 0..25 -> FreeBoard.Key(x, y, letters = "${'a' + i}")
                in 26..30 -> FreeBoard.Key(x, y, does = listOf("space", "delete", "enter", "shift", "symbols")[i - 26])
                else -> FreeBoard.Key(x, y, types = "1", room = if (i == 523) 3000.0 else 0.0)
            }
        }
        assertEquals(524, keys.size)
        assertEveryPointIsItsOwn(TestBoards.board("fullest", BoardFile.HIGHEST, keys))
    }

    @Test
    fun everyFunctionOfAKeyHasItsName() {
        val codes = KeyCode::class.java.declaredFields.filter { it.type == Int::class.javaPrimitiveType }.associate { it.name.lowercase() to it.getInt(null) }
        assertEquals(codes - "letters", FreeBoard.FUNCTIONS.mapValues { it.value.code })
    }

    @Test
    fun aLinkHoldsTheFile() {
        val bytes = file.toByteArray()
        for (link in listOf(Base64.getUrlEncoder(), Base64.getUrlEncoder().withoutPadding()).map { it.encodeToString(bytes) }) {
            assertEquals(BoardReading.Good(TestBoards.read(file)), BoardFile.readLink(link))
        }
        fun why(link: String?) = (BoardFile.readLink(link) as BoardReading.Refused).why
        for (empty in listOf(null, "")) assertEquals("The link holds no board.", why(empty))
        assertEquals("The link is damaged: what follows the # is not base64url.", why("%%%"))
        assertEquals("The link is damaged: what it holds is not text in UTF-8.", why(Base64.getUrlEncoder().encodeToString(byteArrayOf(-1, -2, -3))))
        assertEquals("Line 1: a { is missing.", why(Base64.getUrlEncoder().encodeToString("board".toByteArray())))
    }

    @Test
    fun shapeAndFaceRoundTripAndRejectUnknownValues() {
        val base = TestBoards.ofFile("voronoi_10_a")
        for (shape in FreeBoard.SHAPES) for (face in FreeBoard.FACES) {
            val styled = base.copy(shape = shape, face = face)
            val written = BoardFile.write(styled)
            if (shape == FreeBoard.SHAPE_VORONOI) assertTrue("\"shape\"" !in written) else assertTrue("\"shape\": \"$shape\"" in written)
            if (face == FreeBoard.FACE_PLAIN) assertTrue("\"face\"" !in written) else assertTrue("\"face\": \"$face\"" in written)
            assertEquals(styled, TestBoards.read(written))
        }
        assertNotEquals(base.geometryId, base.copy(shape = FreeBoard.SHAPE_RECTILINEAR).geometryId)
        assertNotEquals(base.geometryId, base.copy(shape = FreeBoard.SHAPE_RECT).geometryId)
        assertEquals(base.geometryId, base.copy(face = FreeBoard.FACE_FLOW).geometryId)
        assertTrue(refusal(with("\"height\": 4.3", "\"height\": 4.3, \"shape\": \"hex\"")).contains("shape \"hex\" is unknown"))
        assertTrue(refusal(with("\"height\": 4.3", "\"height\": 4.3, \"face\": \"spiral\"")).contains("key face \"spiral\" is unknown"))
    }

    @Test
    fun rowHeightsAndKeyWidthsRoundTripAndRejectInvalidValues() {
        val base = TestBoards.ofFile("voronoi_10_a")
        val styled = base.copy(
            shape = FreeBoard.SHAPE_RECT,
            rowHeights = listOf(0.8, 1.2, 1.2, 1.1),
            keys = base.keys.mapIndexed { i, k -> if (i == 0) k.copy(w = 1.65) else k },
        )
        val written = BoardFile.write(styled)
        assertTrue("\"row_heights\": [0.8, 1.2, 1.2, 1.1]" in written)
        assertTrue("\"w\": 1.65" in written)
        assertEquals(styled, TestBoards.read(written))
        assertNotEquals(base.copy(shape = FreeBoard.SHAPE_RECT).geometryId, styled.geometryId)
        assertTrue(refusal(with("\"height\": 4.3", "\"height\": 4.3, \"row_heights\": []")).contains("is empty"))
        assertTrue(refusal(with("\"height\": 4.3", "\"height\": 4.3, \"row_heights\": [0]")).contains("must be between"))
        assertTrue(refusal(with("\"does\": \"space\"", "\"does\": \"space\", \"w\": -1")).contains("must be between"))
    }

    @Test
    fun centerDotAndToolRowDpRoundTripAndRejectInvalidValues() {
        val base = TestBoards.ofFile("voronoi_10_a")
        val withDotOff = base.copy(centerDot = false, toolRowDp = 46)
        val writtenOff = BoardFile.write(withDotOff)
        assertTrue("\"center_dot\": false" in writtenOff)
        assertTrue("\"tool_row_dp\": 46" in writtenOff)
        assertEquals(withDotOff, TestBoards.read(writtenOff))
        assertEquals(base.geometryId, withDotOff.geometryId)

        val withDotOn = base.copy(centerDot = true, toolRowDp = FreeBoard.DEFAULT_TOOL_ROW_DP)
        val writtenOn = BoardFile.write(withDotOn)
        assertTrue("\"center_dot\": true" in writtenOn)
        assertTrue("\"tool_row_dp\"" !in writtenOn)
        assertEquals(base.copy(centerDot = true, toolRowDp = 0), TestBoards.read(writtenOn))

        assertTrue(refusal(with("\"height\": 4.3", "\"height\": 4.3, \"center_dot\": \"yes\"")).contains("not true or false"))
        assertTrue(refusal(with("\"height\": 4.3", "\"height\": 4.3, \"tool_row_dp\": 12")).contains("must be a whole number"))
        assertTrue(refusal(with("\"height\": 4.3", "\"height\": 4.3, \"tool_row_dp\": 120")).contains("must be a whole number"))
        assertTrue(refusal(with("\"height\": 4.3", "\"height\": 4.3, \"tool_row_dp\": 48.5")).contains("must be a whole number"))
    }
}
