package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.board.BoardFile
import com.fuseki.mcpheekeyboard.board.BoardLabels
import com.fuseki.mcpheekeyboard.board.BoardOnScreen
import com.fuseki.mcpheekeyboard.board.BoardReading
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.CanonicalKeyMapper
import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class UnifiedReleaseRegressionTest {

    @Test
    fun freeBoardOnScreenMapsAllKeysAndCanonicalCoords() {
        val board = TestBoards.all.first()
        val design = PrefsStore.QwertyDesign.of(board)
        val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
        val onScreen = BoardOnScreen(
            board = board,
            rows = rows,
            setting = PrefsStore.TouchAdaptMode.OFF,
            learned = List(26) { Aim.PAINTED },
            width = 1080f,
            keyHeight = 160f,
            gapAcross = 10f,
            gapDown = 14f,
        )
        assertEquals(board.keys.size, onScreen.drawn.size)
        val mapper = CanonicalKeyMapper.of(onScreen.pressed)
        val letterInks = onScreen.drawn
            .filterKeys { (r, c) -> rows[r][c].isLetterKey }
            .mapValues { listOf(KeyCell.Ink(-18f, -14f, 18f, 14f)) }
        val places = BoardLabels.ofLetters(onScreen.drawn, letterInks, air = 4f, smallest = 0.35f)
        assertEquals(letterInks.size, places.size)

        for ((index, key) in board.keys.withIndex()) {
            val cell = onScreen.drawn[0 to index]
            assertNotNull("Missing cell for key $index", cell)
            val hit = onScreen.pressed.keyAt(key.x * 1080.0, key.y * 160.0)
            assertEquals(0 to index, hit)
            val canon = mapper.toCanonical(cell!!.aim.x, cell.aim.y)
            assertTrue(canon.x.isFinite() && canon.y.isFinite())
        }
    }

    @Test
    fun boardFileRefusesOversizedInputsBeforeFullParse() {
        val huge = " ".repeat(BoardFile.MAX_FILE_BYTES + 1)
        assertTrue(BoardFile.read(huge) is BoardReading.Refused)

        val hugeLink = "A".repeat(((BoardFile.MAX_FILE_BYTES + 2) / 3) * 4 + 4)
        assertTrue(BoardFile.readLink(hugeLink) is BoardReading.Refused)

        val hugeName = """{"format":1,"id":"ok_board","name":"${"a".repeat(300)}","code":"OK","height":4,"keys":[]}"""
        assertTrue(BoardFile.read(hugeName) is BoardReading.Refused)

        val limit = BoardFile.mostKeys(BoardFile.HIGHEST)
        val manyKeys = (0..limit).joinToString(",") { """{"x":0.5,"y":0.5,"does":"space"}""" }
        val tooMany = """{"format":1,"id":"many_keys","name":"Many","code":"MK","height":10,"keys":[$manyKeys]}"""
        assertTrue(BoardFile.read(tooMany) is BoardReading.Refused)

        val valid = TestBoards.all.first()
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(BoardFile.write(valid).toByteArray(Charsets.UTF_8))
        assertEquals(BoardReading.Good(valid), BoardFile.readLink(encoded))
    }

    @Test
    fun manifestDeclaresBoardImportActivityForBoardScheme() {
        val manifest = listOf(File("app/src/main/AndroidManifest.xml"), File("src/main/AndroidManifest.xml"))
            .first { it.isFile }
            .readText()
        assertTrue(manifest.contains("android:name=\".board.BoardImportActivity\""))
        assertTrue(manifest.contains("android:scheme=\"mcphee-keyboard\""))
        assertTrue(manifest.contains("android:host=\"board\""))
    }

    @Test
    fun telemetryRepositoryGatesBoardRetentionWhenWithheld() {
        val repoSrc = ServiceSource.main.resolve("telemetry/TelemetryRepository.kt").readText()
        assertTrue(repoSrc.contains("if (board != null && contentWithheld == null) store.keepBoard(board, startedAtMs)"))
    }

    @Test
    fun personalModelRequiresCausalTargetOperationIdToRevertAutoCorrect() {
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { it != "fomr" })
        repeat(2) { idx ->
            builder.addTypedText("from")
            builder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "auto_correct",
                    beforeWord = "fomr",
                    afterWord = "from",
                    operationId = "ac_$idx",
                    sessionId = 42L,
                ),
            )
            // Later separate word in the same session without targetOperationId must NOT undo ac_$idx.
            builder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "tap_suggestion_accepted",
                    beforeWord = "fomr",
                    afterWord = "fomr",
                    operationId = "ts_$idx",
                    targetOperationId = null,
                    sessionId = 42L,
                ),
            )
        }
        val kept = builder.build()
        assertEquals("Unlinked literal tap must not undo prior auto_correct", "from", kept.verifiedCorrection("fomr")?.target)

        // With causal targetOperationId linking back to ac_$idx, the revert IS recorded.
        val causalBuilder = PersonalTypingModel.Builder(isVerifiedWord = { it != "fomr" })
        repeat(2) { idx ->
            causalBuilder.addTypedText("fomr")
            causalBuilder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "auto_correct",
                    beforeWord = "fomr",
                    afterWord = "from",
                    operationId = "ac_$idx",
                    sessionId = 42L,
                ),
            )
            causalBuilder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "tap_suggestion_accepted",
                    beforeWord = "fomr",
                    afterWord = "fomr",
                    operationId = "ts_$idx",
                    targetOperationId = "ac_$idx",
                    sessionId = 42L,
                ),
            )
        }
        val reverted = causalBuilder.build()
        assertNull("Causally linked literal tap must revert prior auto_correct", reverted.verifiedCorrection("fomr"))
    }

    @Test
    fun repeatedApostrophesDoNotCauseExponentialRescoring() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
            TestLexiconAssets.commonNamesText,
            TestLexiconAssets.webListText,
            TestLexiconAssets.oneLetterWordsText,
        )
        val pathological = "a'b'c'd'e'f'g'h'i'j'k'l'm'n'o'p'q'r's't'u'v'w'x'y'z"
        val t0 = System.nanoTime()
        val decision = suggester.decide(pathological, textBefore = "")
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertNotNull(decision)
        assertTrue("Expected linear scoring on repeated apostrophes, took ${elapsedMs}ms", elapsedMs < 500L)
    }
}
