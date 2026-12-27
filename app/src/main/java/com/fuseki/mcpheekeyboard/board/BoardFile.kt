package com.fuseki.mcpheekeyboard.board

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.ui.KeyBorders
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/** What came of reading a board file. */
sealed interface BoardReading {
    data class Good(val board: FreeBoard) : BoardReading

    /** [why] says in plain English what is wrong with the file. */
    data class Refused(val why: String) : BoardReading
}

/**
 * The file of a [FreeBoard], format 1 (docs/FREE-BOARDS.md). Files come in by a link that anybody can write, so everything that
 * the format does not say is refused, and nothing in a file can make the reading long.
 */
object BoardFile {
    const val FORMAT = 1

    /** In key heights. A phone's screen is 12 to 14 key heights high, and what is written has to stay in sight. */
    const val HIGHEST = 10.0

    /**
     * The least distance between two points, in steps of [KeyBorders.ACROSS] and [KeyBorders.DOWN]: a tenth of a key height, and as
     * much across.
     */
    const val NEAREST = 0.1 / KeyBorders.DOWN

    /** File systems take names of up to 255 bytes. */
    private const val LONGEST_ID = 255 - ".json.new".length

    /** A line of the list of layouts, and the small button of a layout, have room for so many characters. */
    private const val LONGEST_NAME = 40
    private const val LONGEST_CODE = 5

    /** A long press shows its characters in one row across the screen. With more of them a finger would miss them more often than hit them. */
    private val LONGEST_LONG = floor(1 / (2 * KeyBorders.ACROSS)).toInt()

    /** The functions that a keyboard cannot do without. */
    private val NEEDED = listOf("space", "delete", "enter", "shift", "symbols")

    /**
     * So many keys at most: with more of them a key would on average be smaller than the scatter of the presses on both sides of its
     * point, and be missed more often than hit.
     */
    fun mostKeys(height: Double): Int = floor(height / (2 * KeyBorders.ACROSS * 2 * KeyBorders.DOWN)).toInt()

    /** Upper bound on JSON text length derived from the physical key-count ceiling at [HIGHEST] height. */
    val MAX_FILE_BYTES: Int = (mostKeys(HIGHEST) + 4) * 256

    /** Upper bound on base64url link fragment length corresponding to [MAX_FILE_BYTES]. */
    private val MAX_LINK_CHARS: Int = ((MAX_FILE_BYTES + 2) / 3) * 4

    /** Upper bound on any single JSON string value in format 1 (largest valid string is an id up to [LONGEST_ID]). */
    private val MAX_STRING_CHARS: Int = LONGEST_ID

    /** From here on a key has the whole board, but for the points of the others: more [FreeBoard.Key.room] changes nothing. */
    fun mostRoom(height: Double): Double {
        val across = 1 / KeyBorders.ACROSS
        val down = height / KeyBorders.DOWN
        return across * across + down * down
    }

    fun read(text: String): BoardReading {
        if (text.length > MAX_FILE_BYTES) {
            return BoardReading.Refused("The board file is too large (${text.length} characters; at most $MAX_FILE_BYTES).")
        }
        return try {
            BoardReading.Good(Reader(text).board())
        } catch (refusal: Refusal) {
            BoardReading.Refused(refusal.why)
        }
    }

    /** The board in a link `mcphee-keyboard://board#...`: [afterTheHash] is the file in UTF-8, written as base64url. */
    fun readLink(afterTheHash: String?): BoardReading {
        if (afterTheHash.isNullOrEmpty()) return BoardReading.Refused("The link holds no board.")
        if (afterTheHash.length > MAX_LINK_CHARS) {
            return BoardReading.Refused("The board link is too large (${afterTheHash.length} characters; at most $MAX_LINK_CHARS).")
        }
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(afterTheHash))).toString()
        } catch (_: IllegalArgumentException) {
            return BoardReading.Refused("The link is damaged: what follows the # is not base64url.")
        } catch (_: CharacterCodingException) {
            return BoardReading.Refused("The link is damaged: what it holds is not text in UTF-8.")
        }
        return read(text)
    }

    /** [read] gives the same board again. */
    fun write(board: FreeBoard): String = buildString {
        fun text(value: String) = append('"').append(value.replace("\\", "\\\\").replace("\"", "\\\"")).append('"')
        append("{\"format\": ").append(FORMAT).append(", \"id\": ")
        text(board.id)
        append(", \"name\": ")
        text(board.name)
        append(", \"code\": ")
        text(board.code)
        append(", \"height\": ").append(board.height)
        if (board.shape != FreeBoard.SHAPE_VORONOI) {
            append(", \"shape\": ")
            text(board.shape)
        }
        if (board.face != FreeBoard.FACE_PLAIN) {
            append(", \"face\": ")
            text(board.face)
        }
        if (board.centerDot != null) {
            append(", \"center_dot\": ").append(board.centerDot)
        }
        if (board.toolRowDp in FreeBoard.MIN_TOOL_ROW_DP..FreeBoard.MAX_TOOL_ROW_DP && board.toolRowDp != FreeBoard.DEFAULT_TOOL_ROW_DP) {
            append(", \"tool_row_dp\": ").append(board.toolRowDp)
        }
        if (board.rowHeights.isNotEmpty()) {
            append(", \"row_heights\": [")
            board.rowHeights.forEachIndexed { i, rh ->
                if (i > 0) append(", ")
                append(rh)
            }
            append(']')
        }
        append(",\n \"keys\": [")
        for ((i, key) in board.keys.withIndex()) {
            append(if (i == 0) "\n" else ",\n").append("  {\"x\": ").append(key.x).append(", \"y\": ").append(key.y)
            for ((name, value) in listOf("letters" to key.letters, "does" to key.does, "types" to key.types, "long" to key.long)) {
                if (value.isEmpty()) continue
                append(", \"").append(name).append("\": ")
                text(value)
            }
            if (key.room != 0.0) append(", \"room\": ").append(key.room)
            if (key.w > 0.0) append(", \"w\": ").append(key.w)
            append('}')
        }
        append("\n ]}\n")
    }

    private class Refusal(val why: String) : Exception(why)

    /** Knows every place where the format has a value, so it never follows one that is nested deeper. */
    private class Reader(private val text: String) {
        private var at = 0

        fun board(): FreeBoard {
            var id: String? = null
            var name: String? = null
            var code: String? = null
            var height: Double? = null
            var shape: String = FreeBoard.SHAPE_VORONOI
            var face: String = FreeBoard.FACE_PLAIN
            var centerDot: Boolean? = null
            var toolRowDp = 0
            var rowHeights: List<Double> = emptyList()
            var keys: List<FreeBoard.Key>? = null
            var format: Double? = null
            fields { field ->
                when (field) {
                    "format" -> format = number(field).also {
                        if (it != FORMAT.toDouble()) refuse("The file has format ${plain(it)}. This version of the keyboard reads format $FORMAT.")
                    }
                    "id" -> id = string(field)
                    "name" -> name = string(field)
                    "code" -> code = string(field)
                    "height" -> height = number(field)
                    "shape" -> shape = string(field).also {
                        if (it !in FreeBoard.SHAPES) refuse("The shape \"${shown(it)}\" is unknown. Use one of ${FreeBoard.SHAPES.joinToString(", ")}.")
                    }
                    "face" -> face = string(field).also {
                        if (it !in FreeBoard.FACES) refuse("The key face \"${shown(it)}\" is unknown. Use one of ${FreeBoard.FACES.joinToString(", ")}.")
                    }
                    "center_dot" -> centerDot = bool(field)
                    "tool_row_dp" -> toolRowDp = number(field).let { raw ->
                        val intVal = raw.toInt()
                        if (raw != intVal.toDouble() || intVal !in FreeBoard.MIN_TOOL_ROW_DP..FreeBoard.MAX_TOOL_ROW_DP) {
                            refuse("The tool row height ${plain(raw)} must be a whole number between ${FreeBoard.MIN_TOOL_ROW_DP} and ${FreeBoard.MAX_TOOL_ROW_DP} dp.")
                        }
                        if (intVal == FreeBoard.DEFAULT_TOOL_ROW_DP) 0 else intVal
                    }
                    "row_heights" -> rowHeights = numberList(field)
                    "keys" -> keys = keys()
                    else -> refuseHere("a board has no field \"${shown(field)}\"")
                }
            }
            skipSpace()
            if (at < text.length) refuseHere("something follows after the end of the board")
            format ?: missing("format")
            return checked(
                FreeBoard(
                    id = id ?: missing("id"),
                    name = name ?: missing("name"),
                    code = code ?: missing("code"),
                    height = height ?: missing("height"),
                    keys = (keys ?: missing("keys")).sortedWith(FreeBoard.FROM_THE_TOP),
                    shape = shape,
                    face = face,
                    centerDot = centerDot,
                    toolRowDp = toolRowDp,
                    rowHeights = rowHeights,
                ),
            )
        }

        private fun numberList(field: String): List<Double> {
            val out = ArrayList<Double>()
            expect('[', "\"$field\" is not a list")
            if (next() == ']') refuseHere("\"$field\" is empty")
            while (true) {
                if (out.size >= 20) refuse("\"$field\" has too many rows (at most 20).")
                val v = number(field)
                if (v <= 0.0 || v > HIGHEST) refuse("Row height ${plain(v)} in \"$field\" must be between 0 and ${plain(HIGHEST)}.")
                out += v
                if (next() == ']') break
                expect(',', "a comma or ] is missing in \"$field\"")
            }
            at++
            return out
        }

        private fun keys(): List<FreeBoard.Key> {
            val keys = ArrayList<FreeBoard.Key>()
            val limit = mostKeys(HIGHEST)
            expect('[', "\"keys\" is not a list")
            if (next() == ']') refuseHere("the list of keys is empty")
            while (true) {
                if (keys.size >= limit) {
                    refuse("The board has more than $limit keys. A finger can hit $limit at most on ${plain(HIGHEST)} key heights.")
                }
                keys += key(keys.size + 1)
                if (next() == ']') break
                expect(',', "a comma or ] is missing after a key")
            }
            at++
            return keys
        }

        private fun key(place: Int): FreeBoard.Key {
            var x: Double? = null
            var y: Double? = null
            var room = 0.0
            var w = 0.0
            val texts = LinkedHashMap<String, String>()
            fields { field ->
                when (field) {
                    "x" -> x = number(field)
                    "y" -> y = number(field)
                    "room" -> room = number(field)
                    "w" -> w = number(field).also {
                        if (it <= 0.0 || it > 50.0) refuse("Key $place has width \"w\"=${plain(it)}; it must be between 0 and 50.")
                    }
                    "letters", "does", "types", "long" -> texts[field] = string(field).ifEmpty { refuseHere("\"$field\" is empty") }
                    else -> refuseHere("a key has no field \"${shown(field)}\"")
                }
            }
            val said = texts.keys - "long"
            if (said.isEmpty()) refuse("Key $place has none of \"letters\", \"does\" and \"types\".")
            if (said.size > 1) refuse("Key $place has ${said.joinToString(" and ") { "\"$it\"" }}. A key has one of them.")
            return FreeBoard.Key(
                x = x ?: refuse("Key $place has no \"x\"."),
                y = y ?: refuse("Key $place has no \"y\"."),
                letters = texts["letters"].orEmpty(),
                does = texts["does"].orEmpty(),
                types = texts["types"].orEmpty(),
                long = texts["long"].orEmpty(),
                room = room,
                w = w,
            )
        }

        // --- what the values may be ---

        private fun checked(board: FreeBoard): FreeBoard {
            checkNames(board)
            val height = board.height
            if (height <= 0) refuse("The height of the board is ${plain(height)}. It has to be more than 0 key heights.")
            if (height > HIGHEST) {
                refuse("The board is ${plain(height)} key heights high. Up to ${plain(HIGHEST)} leave room on the screen for what is written.")
            }
            if (board.keys.size > mostKeys(height)) {
                refuse("The board has ${board.keys.size} keys. A finger can hit ${mostKeys(height)} at most on ${plain(height)} key heights.")
            }
            for (key in board.keys) check(key, height)
            for (letter in 'a'..'z') {
                val on = board.keys.sumOf { key -> key.letters.count { it == letter } }
                if (on == 0) refuse("The letter $letter is on no key.")
                if (on > 1) refuse("The letter $letter is there $on times.")
            }
            for (function in NEEDED) if (board.keys.none { it.does == function }) refuse("No key does \"$function\".")
            for ((i, key) in board.keys.withIndex()) for (other in board.keys.subList(i + 1, board.keys.size)) {
                val apart = hypot((other.x - key.x) / KeyBorders.ACROSS, (other.y - key.y) / KeyBorders.DOWN)
                if (apart < NEAREST) refuse("The points of ${nameOf(key)} and ${nameOf(other)} are nearer to each other than a tenth of a key height.")
            }
            return board
        }

        private fun checkNames(board: FreeBoard) {
            val id = board.id
            if (id.isEmpty() || id.any { it !in 'a'..'z' && it !in '0'..'9' && it != '_' }) {
                refuse("The id \"${shown(id)}\" does not consist of the letters a to z, digits and _.")
            }
            if (id.length > LONGEST_ID) refuse("The id has ${id.length} characters. A file name has room for $LONGEST_ID.")
            if (PrefsStore.QwertyDesign.BUILT_IN.any { it.id == id } || PrefsStore.LayoutLineage.allEntries().any { it.recordedDesign == id }) {
                refuse("The id \"$id\" belongs to a layout of the app, or did so earlier.")
            }
            for ((field, value, longest) in listOf(Triple("name", board.name, LONGEST_NAME), Triple("code", board.code, LONGEST_CODE))) {
                if (value.isBlank()) refuse("The $field is empty.")
                if (value.length > longest) refuse("The $field has ${value.length} characters. There is room for $longest.")
                if (value != value.trim() || !isWritten(value)) refuse("The $field \"${shown(value)}\" has characters that cannot be seen.")
            }
        }

        private fun check(key: FreeBoard.Key, height: Double) {
            val name = nameOf(key)
            if (key.letters.any { it !in 'a'..'z' }) refuse("The letters \"${shown(key.letters)}\" are not all small letters from a to z.")
            if (key.does.isNotEmpty() && key.does !in FreeBoard.FUNCTIONS) {
                refuse("No key can do \"${shown(key.does)}\". A key can do ${FreeBoard.FUNCTIONS.keys.joinToString(", ")}.")
            }
            if (key.types.isNotEmpty()) {
                if (key.types.length != 1 || !isMark(key.types[0])) refuse("\"types\" is \"${shown(key.types)}\". It has to be one character that can be seen.")
                if (key.types[0].lowercaseChar() in 'a'..'z') refuse("A key types the letter ${key.types}. Letters belong into \"letters\".")
            }
            if (key.long.isNotEmpty()) {
                if (key.does.isNotEmpty()) refuse("$name has \"long\". Only keys that type something offer characters.")
                if (key.letters.length > 1) refuse("$name has \"long\". A key with several letters offers its letters.")
                if (!key.long.all(::isMark)) refuse("\"long\" of $name has characters that cannot be shown one by one.")
                if (key.long.length > LONGEST_LONG) {
                    refuse("\"long\" of $name has ${key.long.length} characters. A row across the screen has room for $LONGEST_LONG that a finger can hit.")
                }
            }
            if (key.x !in 0.0..1.0) refuse("$name is outside the board: its x is ${plain(key.x)}, and the board goes from 0 to 1.")
            if (key.y !in 0.0..height) refuse("$name is outside the board: its y is ${plain(key.y)}, and the board goes from 0 to ${plain(height)}.")
            val most = mostRoom(height)
            if (abs(key.room) > most) refuse("The room of $name is ${plain(key.room)}. From ${plain(floor(most))} on more room changes nothing.")
        }

        private fun nameOf(key: FreeBoard.Key): String = when {
            key.letters.isNotEmpty() -> "the key \"${shown(key.letters)}\""
            key.types.isNotEmpty() -> "the key \"${shown(key.types)}\""
            else -> "the key ${shown(key.does)}"
        }

        /** A character that a key can show and type by itself. */
        private fun isMark(char: Char): Boolean = !char.isWhitespace() && !char.isSurrogate() && isWritten("$char") &&
            char.category !in setOf(CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK)

        /** Nothing in [value] is invisible, turns the direction of the text round or has no place in a file. */
        private fun isWritten(value: String): Boolean = Charsets.UTF_8.newEncoder().canEncode(value) && value.none {
            it.category in setOf(
                CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR,
                CharCategory.PRIVATE_USE, CharCategory.UNASSIGNED,
            )
        }

        /** [value] as far as a message has room for it. */
        private fun shown(value: String): String {
            val start = value.take(SHOWN).map { if (it.isSurrogate() || !isWritten("$it")) '\uFFFD' else it }.joinToString("")
            return if (value.length > SHOWN) "$start\u2026" else start
        }

        private fun plain(number: Double): String = if (number == floor(number) && abs(number) < 1e9) "${number.toLong()}" else "$number"

        // --- JSON ---

        /** Hands every name of the object that begins here to [value], which has to read what belongs to it. */
        private inline fun fields(value: (String) -> Unit) {
            val seen = HashSet<String>()
            expect('{', "a { is missing")
            if (next() != '}') {
                while (true) {
                    val name = string("the name of a field")
                    if (!seen.add(name)) refuseHere("\"${shown(name)}\" is there twice")
                    expect(':', "a : is missing after \"${shown(name)}\"")
                    value(name)
                    if (next() == '}') break
                    expect(',', "a comma or } is missing")
                }
            }
            at++
        }

        private fun string(what: String): String {
            if (next() != '"') refuseHere("$what is not text in quotation marks")
            at++
            val out = StringBuilder()
            while (true) {
                val char = text.getOrNull(at++) ?: refuseHere("the quotation marks are not closed")
                when {
                    char == '"' -> return out.toString()
                    char < ' ' -> refuseHere("text in quotation marks goes on in the next line or has a control character")
                    out.length >= MAX_STRING_CHARS -> refuseHere("$what has more than $MAX_STRING_CHARS characters")
                    char == '\\' -> out.append(escaped())
                    else -> out.append(char)
                }
            }
        }

        private fun escaped(): Char = when (val char = text.getOrNull(at++)) {
            '"', '\\', '/' -> char
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                val digits = text.substring(at, minOf(at + 4, text.length))
                if (digits.length < 4 || digits.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) refuseHere("\\u is not followed by four hexadecimal digits")
                at += 4
                digits.toInt(16).toChar()
            }
            else -> refuseHere("there is a \\ that means nothing")
        }

        private fun bool(what: String): Boolean {
            next()
            return when {
                text.startsWith("true", at) -> {
                    at += 4
                    true
                }
                text.startsWith("false", at) -> {
                    at += 5
                    false
                }
                else -> refuseHere("\"$what\" is not true or false")
            }
        }

        private fun number(what: String): Double {
            next()
            val from = at
            fun digits(): Boolean {
                val first = at
                while (text.getOrNull(at) in '0'..'9') at++
                return at > first
            }
            if (text.getOrNull(at) == '-') at++
            val whole = at
            var good = digits() && (text[whole] != '0' || at == whole + 1)
            if (good && text.getOrNull(at) == '.') {
                at++
                good = digits()
            }
            if (good && (text.getOrNull(at) == 'e' || text.getOrNull(at) == 'E')) {
                at++
                if (text.getOrNull(at) == '+' || text.getOrNull(at) == '-') at++
                good = digits()
            }
            if (!good) refuseHere("\"$what\" is not a number")
            val written = text.substring(from, at)
            val number = written.toDouble()
            if (!number.isFinite()) refuseHere("\"$what\" is ${shown(written)}, which is too large")
            return number + 0.0 // no -0.0
        }

        /** The next character that is no space; it is not passed yet. */
        private fun next(): Char? {
            skipSpace()
            return text.getOrNull(at)
        }

        private fun skipSpace() {
            while (at < text.length && text[at] in " \t\r\n") at++
        }

        private fun expect(char: Char, otherwise: String) {
            if (next() != char) refuseHere(otherwise)
            at++
        }

        private fun missing(field: String): Nothing = refuse("The board has no \"$field\".")

        private fun refuseHere(why: String): Nothing = refuse("Line ${text.take(at).count { it == '\n' } + 1}: $why.")

        private fun refuse(why: String): Nothing = throw Refusal(why.replaceFirstChar { it.uppercaseChar() })
    }

    /** So many characters of what is wrong in a file are repeated in the message. */
    private const val SHOWN = 24
}
