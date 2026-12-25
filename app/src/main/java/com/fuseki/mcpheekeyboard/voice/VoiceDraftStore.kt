package com.fuseki.mcpheekeyboard.voice

import android.content.Context
import android.content.SharedPreferences
import com.fuseki.mcpheekeyboard.PrefsStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The unsent voice draft, and the words that left the deck. Dictated prose lives in credential-protected
 * storage, which no one can read until the user first unlocks the device; opening this store before then
 * throws.
 *
 * Writes are synchronous, so an acknowledged write survives a process kill.
 */
class VoiceDraftStore internal constructor(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(openCredentialProtected(context))

    var draft: VoiceDraft? = read(KEY_DRAFT, KEY_UNCONFIRMED)
        private set

    /**
     * What the deck held when it was closed, before each Undo, and when it was inserted: the newest first, and the same
     * words once. All of it stays insertable until the next dictation is inserted. Cancel and Undo can be a slip of the
     * finger, a sound that the microphone caught is no next dictation, and no read of a field proves what it kept. What
     * may not be stored is known to this process only.
     */
    var past: List<PastDictation> = readPast()
        private set

    /** Writes [next], or deletes the draft when null, and returns whether that reached storage. */
    fun save(next: VoiceDraft?): Boolean = write(next, past)

    /** Undo takes words off the deck, which held [all]. */
    fun keepBeforeUndo(all: PastDictation): Boolean = write(draft, inFront(all))

    /** The deck closed without an insert, with [left] on it. */
    fun closeWithoutInsert(left: PastDictation): Boolean = write(null, if (left.words.text.isEmpty()) past else inFront(left))

    /**
     * [inserted] left the deck for a field. The others make way, except earlier states of the same dictation. They stay
     * when this one is a past one shown [again], and when nothing of it may be stored: with [fieldWithheld], where the
     * field keeps its content out of storage, that is all of it. Its name now belongs to this insert, so these words
     * go by another one from here on.
     */
    fun closeInserted(inserted: PastDictation, again: Boolean, fieldWithheld: Boolean): Boolean {
        val (own, others) = inFront(inserted).partition { it.id == inserted.id }
        val id = newDictationId()
        val kept = own.map { (words) ->
            PastDictation(if (fieldWithheld) words.copy(withheld = listOf(words.text.indices)) else words, id)
        }
        return write(null, if (again || kept.first().words.storable == null) kept + others else kept)
    }

    /** Moves a draft that builds 136 to 146 kept in device-protected storage here, then deletes that copy. */
    fun adoptLegacyDraft(prefsStore: PrefsStore) {
        val legacy = prefsStore.legacyVoiceDraft
        if (legacy != null && draft == null) {
            check(save(VoiceDraft(legacy))) { "VOICE_DRAFT_MOVE_FAILED" }
        }
        prefsStore.removeLegacyVoiceDraft()
    }

    private fun inFront(newest: PastDictation): List<PastDictation> =
        listOf(newest) + past.filterNot { it.words.text == newest.words.text }

    /** In one write, so that at no moment storage is without words that only change their place. */
    private fun write(nextDraft: VoiceDraft?, nextPast: List<PastDictation>): Boolean {
        if (nextDraft == draft && nextPast == past) return true
        val write = prefs.edit()
        if (nextDraft == null) {
            write.remove(KEY_DRAFT).remove(KEY_UNCONFIRMED)
        } else {
            write.putString(KEY_DRAFT, nextDraft.text).putString(KEY_UNCONFIRMED, encodeRanges(nextDraft.unconfirmed))
        }
        if (nextPast != past) {
            val stored = nextPast.mapNotNull { (words, id) -> words.storable?.let { Stored(it.text, encodeRanges(it.unconfirmed), id) } }
            write.putString(KEY_PAST, Json.encodeToString(stored)).remove(KEY_ONE).remove(KEY_ONE_UNCONFIRMED)
        }
        if (!write.commit()) return false
        draft = nextDraft
        past = nextPast
        return true
    }

    private fun read(textKey: String, marksKey: String): VoiceDraft? =
        prefs.getString(textKey, null)?.takeIf { it.isNotBlank() }?.let { text ->
            // Marks past the end belong to other words: a build that knows no marks replaced only the text.
            VoiceDraft(text, decodeRanges(prefs.getString(marksKey, null).orEmpty()).filter { it.last < text.length })
        }

    private fun readPast(): List<PastDictation> {
        val one = read(KEY_ONE, KEY_ONE_UNCONFIRMED)?.let { PastDictation(it, newDictationId()) }
        val stored = prefs.getString(KEY_PAST, null)?.let { Json.decodeFromString<List<Stored>>(it) }.orEmpty()
        return listOfNotNull(one) + stored.map { PastDictation(VoiceDraft(it.text, decodeRanges(it.unconfirmed)), it.id) }
    }

    /** One of [past] in storage. */
    @Serializable
    private class Stored(val text: String, val unconfirmed: String, val id: String)

    private companion object {
        const val PREFS_NAME = "mcphee_voice_draft"
        const val KEY_DRAFT = "voice_draft_text"
        const val KEY_UNCONFIRMED = "voice_draft_unconfirmed"
        const val KEY_PAST = "voice_past_dictations"

        /** Where earlier builds kept the one they knew, the last that was inserted. */
        const val KEY_ONE = "voice_last_dictation"
        const val KEY_ONE_UNCONFIRMED = "voice_last_unconfirmed"

        fun openCredentialProtected(context: Context): SharedPreferences {
            val appContext = context.applicationContext
            check(!appContext.isDeviceProtectedStorage) { "Voice drafts need credential-protected storage" }
            return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        fun encodeRanges(ranges: List<IntRange>): String = ranges.joinToString(",") { "${it.first}-${it.last}" }

        fun decodeRanges(stored: String): List<IntRange> =
            stored.split(',').filter { it.isNotEmpty() }.map { it.substringBefore('-').toInt()..it.substringAfter('-').toInt() }
    }
}
