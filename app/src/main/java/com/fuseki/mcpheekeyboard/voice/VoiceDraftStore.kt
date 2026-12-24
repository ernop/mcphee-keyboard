package com.fuseki.mcpheekeyboard.voice

import android.content.Context
import android.content.SharedPreferences
import com.fuseki.mcpheekeyboard.PrefsStore

/**
 * The unsent voice draft, and the last dictation that left the deck through Insert. Dictated prose
 * lives in credential-protected storage, which no one can read until the user first unlocks the
 * device; opening this store before then throws.
 *
 * Writes are synchronous, so an acknowledged write survives a process kill.
 */
class VoiceDraftStore internal constructor(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(openCredentialProtected(context))

    var draft: VoiceDraft? = prefs.getString(KEY_DRAFT, null)?.takeIf { it.isNotBlank() }?.let { text ->
        // Marks past the end belong to other words: a build that knows no marks replaced only the text.
        VoiceDraft(text, decodeRanges(prefs.getString(KEY_UNCONFIRMED, null).orEmpty()).filter { it.last < text.length })
    }
        private set

    /**
     * Insertable again until the next dictation replaces it, since no read of a field proves what it
     * kept. A withheld one is known to this process only.
     */
    var lastDictation: VoiceSegment? = prefs.getString(KEY_LAST, null)?.let { VoiceSegment(it) }
        private set

    /** Writes [next], or deletes the draft when null, and returns whether that reached storage. */
    fun save(next: VoiceDraft?): Boolean {
        if (next == draft) return true
        if (!prefs.edit().putDraft(next).commit()) return false
        draft = next
        return true
    }

    /** The draft was inserted: [inserted] becomes the last dictation in the same write that deletes the draft. */
    fun moveDraftToLast(inserted: VoiceSegment): Boolean {
        val write = prefs.edit().putDraft(null)
        if (inserted.withheld) write.remove(KEY_LAST) else write.putString(KEY_LAST, inserted.text)
        if (!write.commit()) return false
        draft = null
        lastDictation = inserted
        return true
    }

    /** Moves a draft that builds 136 to 146 kept in device-protected storage here, then deletes that copy. */
    fun adoptLegacyDraft(prefsStore: PrefsStore) {
        val legacy = prefsStore.legacyVoiceDraft
        if (legacy != null && draft == null) {
            check(save(VoiceDraft(legacy))) { "VOICE_DRAFT_MOVE_FAILED" }
        }
        prefsStore.removeLegacyVoiceDraft()
    }

    private fun SharedPreferences.Editor.putDraft(draft: VoiceDraft?): SharedPreferences.Editor =
        if (draft == null) {
            remove(KEY_DRAFT).remove(KEY_UNCONFIRMED)
        } else {
            putString(KEY_DRAFT, draft.text).putString(KEY_UNCONFIRMED, encodeRanges(draft.unconfirmed))
        }

    private companion object {
        const val PREFS_NAME = "mcphee_voice_draft"
        const val KEY_DRAFT = "voice_draft_text"
        const val KEY_UNCONFIRMED = "voice_draft_unconfirmed"
        const val KEY_LAST = "voice_last_dictation"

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
