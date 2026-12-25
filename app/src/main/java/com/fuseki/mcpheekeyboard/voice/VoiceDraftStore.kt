package com.fuseki.mcpheekeyboard.voice

import android.content.Context
import android.content.SharedPreferences
import com.fuseki.mcpheekeyboard.PrefsStore

/**
 * The unsent voice draft, and the last dictation that left the deck through Insert or Cancel. Dictated
 * prose lives in credential-protected storage, which no one can read until the user first unlocks the
 * device; opening this store before then throws.
 *
 * Writes are synchronous, so an acknowledged write survives a process kill.
 */
class VoiceDraftStore internal constructor(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(openCredentialProtected(context))

    var draft: VoiceDraft? = read(KEY_DRAFT, KEY_UNCONFIRMED)
        private set

    /**
     * Insertable until the next dictation replaces it: no read of a field proves what it kept, and Cancel can
     * be a slip of the finger. A withheld one is known to this process only.
     */
    var lastDictation: VoiceDraft? = read(KEY_LAST, KEY_LAST_UNCONFIRMED)
        private set

    /** Writes [next], or deletes the draft when null, and returns whether that reached storage. */
    fun save(next: VoiceDraft?): Boolean {
        if (next == draft) return true
        if (!prefs.edit().putDraft(next).commit()) return false
        draft = next
        return true
    }

    /** [words] left the deck, and become the last dictation in the same write that deletes the draft. */
    fun moveDraftToLast(words: VoiceDraft): Boolean {
        val write = prefs.edit().putDraft(null).put(KEY_LAST, KEY_LAST_UNCONFIRMED, words.takeUnless { it.withheld })
        if (!write.commit()) return false
        draft = null
        lastDictation = words
        return true
    }

    /** The deck closed without an insert, with [words] on it. With none, the last dictation stays the one before. */
    fun closeWithoutInsert(words: VoiceDraft): Boolean =
        if (words.text.isEmpty()) save(null) else moveDraftToLast(words)

    /** Moves a draft that builds 136 to 146 kept in device-protected storage here, then deletes that copy. */
    fun adoptLegacyDraft(prefsStore: PrefsStore) {
        val legacy = prefsStore.legacyVoiceDraft
        if (legacy != null && draft == null) {
            check(save(VoiceDraft(legacy))) { "VOICE_DRAFT_MOVE_FAILED" }
        }
        prefsStore.removeLegacyVoiceDraft()
    }

    private fun read(textKey: String, marksKey: String): VoiceDraft? =
        prefs.getString(textKey, null)?.takeIf { it.isNotBlank() }?.let { text ->
            // Marks past the end belong to other words: a build that knows no marks replaced only the text.
            VoiceDraft(text, decodeRanges(prefs.getString(marksKey, null).orEmpty()).filter { it.last < text.length })
        }

    private fun SharedPreferences.Editor.putDraft(draft: VoiceDraft?) = put(KEY_DRAFT, KEY_UNCONFIRMED, draft)

    private fun SharedPreferences.Editor.put(textKey: String, marksKey: String, words: VoiceDraft?): SharedPreferences.Editor =
        if (words == null) {
            remove(textKey).remove(marksKey)
        } else {
            putString(textKey, words.text).putString(marksKey, encodeRanges(words.unconfirmed))
        }

    private companion object {
        const val PREFS_NAME = "mcphee_voice_draft"
        const val KEY_DRAFT = "voice_draft_text"
        const val KEY_UNCONFIRMED = "voice_draft_unconfirmed"
        const val KEY_LAST = "voice_last_dictation"
        const val KEY_LAST_UNCONFIRMED = "voice_last_unconfirmed"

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
