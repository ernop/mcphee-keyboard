package com.fuseki.mcpheekeyboard.board

import android.util.Log
import com.fuseki.mcpheekeyboard.PrefsStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The boards from files that this keyboard has: a private folder with one file for each id. [open] reads it when the app starts,
 * and it is read again when a board is added or removed. Settings and services do that through [PrefsStore], which also sees to
 * the layout that is chosen.
 */
object BoardFiles {
    private const val TAG = "BoardFiles"
    private const val ENDING = ".json"

    /** A file in the folder that is no board. It stays there until it is removed by its [id], the name of the file. */
    data class Unreadable(val id: String, val why: String)

    /** By name. */
    @Volatile
    var designs: List<PrefsStore.QwertyDesign> = emptyList()
        private set

    @Volatile
    var unreadable: List<Unreadable> = emptyList()
        private set

    private var folder: File? = null

    /** Every part of the app opens the same [folder]; it is read for the first of them. */
    @Synchronized
    fun open(folder: File) {
        if (folder == this.folder) return
        this.folder = folder
        read(folder)
    }

    /** Re-reads the opened boards folder from disk so files pushed via ADB appear immediately. */
    @Synchronized
    fun reload() {
        val current = folder ?: return
        read(current)
    }

    /** Keeps [board], in the place of the one with the same id if there is one. */
    @Synchronized
    fun add(board: FreeBoard) {
        val text = BoardFile.write(board)
        check(BoardFile.read(text) == BoardReading.Good(board)) { "BOARD_CANNOT_BE_KEPT id=${board.id}: ${BoardFile.read(text)}" }
        val folder = Files.createDirectories(opened().toPath())
        val fresh = folder.resolve(board.id + ENDING + ".new")
        // Whatever stops the phone in between, the folder has the whole old file or the whole new one.
        FileOutputStream(fresh.toFile()).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        Files.move(fresh, folder.resolve(board.id + ENDING), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        read(folder.toFile())
    }

    @Synchronized
    fun remove(id: String) {
        val folder = opened()
        Files.delete(File(folder, id + ENDING).toPath())
        read(folder)
    }

    private fun opened(): File = checkNotNull(folder) { "BOARD_FILES_NOT_OPENED" }

    private fun read(folder: File) {
        val boards = ArrayList<FreeBoard>()
        val refused = ArrayList<Unreadable>()
        for (file in folder.listFiles().orEmpty().filter { it.name.endsWith(ENDING) }.sorted()) {
            val id = file.name.removeSuffix(ENDING)
            val byteLen = file.length()
            if (byteLen > BoardFile.MAX_FILE_BYTES) {
                refused += Unreadable(id, "The file is too large ($byteLen bytes; at most ${BoardFile.MAX_FILE_BYTES}).")
                continue
            }
            val text = try {
                file.readText()
            } catch (failure: IOException) {
                refused += Unreadable(id, "The file cannot be read: ${failure.message}.")
                continue
            }
            when (val reading = BoardFile.read(text)) {
                is BoardReading.Good ->
                    if (reading.board.id == id) boards += reading.board else refused += Unreadable(id, "The file holds the board \"${reading.board.id}\".")
                is BoardReading.Refused -> refused += Unreadable(id, reading.why)
            }
        }
        for (file in refused) Log.e(TAG, "BOARD_FILE_REFUSED file=${file.id}$ENDING why=${file.why}")
        designs = boards.sortedWith(compareBy({ it.name.lowercase() }, { it.id })).map(PrefsStore.QwertyDesign::of)
        unreadable = refused
    }
}
