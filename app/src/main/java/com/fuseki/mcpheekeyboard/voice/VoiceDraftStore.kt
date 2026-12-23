package com.fuseki.mcpheekeyboard.voice

import android.content.Context
import android.content.SharedPreferences
import com.fuseki.mcpheekeyboard.PrefsStore

/**
 * The unsent voice draft. Dictated prose lives in credential-protected storage, which no one can
 * read until the user first unlocks the device; opening this store before then throws.
 */
class VoiceDraftStore(context: Context) {

    private val prefs: SharedPreferences
    private var saved: VoiceDraft?

    init {
        val appContext = context.applicationContext
        check(!appContext.isDeviceProtectedStorage) { "Voice drafts need credential-protected storage" }
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        saved = prefs.getString(KEY_DRAFT, null)?.takeIf { it.isNotBlank() }?.let { text ->
            VoiceDraft(
                text = text,
                insertUnconfirmed = prefs.getBoolean(KEY_INSERT_UNCONFIRMED, false),
                wordsLost = prefs.getBoolean(KEY_WORDS_LOST, false),
            )
        }
    }

    val draft: VoiceDraft? get() = saved

    /**
     * Writes [draft] (null or blank text deletes it) and returns whether it reached storage.
     * Writes are synchronous so an acknowledged write survives a process kill; an unchanged draft
     * is not written again.
     */
    fun save(draft: VoiceDraft?): Boolean {
        val next = draft?.takeIf { it.text.isNotBlank() }
        if (next == saved) return true
        val editor = prefs.edit()
        if (next == null) {
            editor.remove(KEY_DRAFT).remove(KEY_INSERT_UNCONFIRMED).remove(KEY_WORDS_LOST)
        } else {
            editor.putString(KEY_DRAFT, next.text)
                .putBoolean(KEY_INSERT_UNCONFIRMED, next.insertUnconfirmed)
                .putBoolean(KEY_WORDS_LOST, next.wordsLost)
        }
        if (!editor.commit()) return false
        saved = next
        return true
    }

    /** Moves a draft that builds 136 to 146 kept in device-protected storage here, then deletes that copy. */
    fun adoptLegacyDraft(prefsStore: PrefsStore) {
        val legacy = prefsStore.legacyVoiceDraft
        if (legacy != null && saved == null) {
            check(save(VoiceDraft(legacy))) { "VOICE_DRAFT_MOVE_FAILED" }
        }
        prefsStore.removeLegacyVoiceDraft()
    }

    private companion object {
        const val PREFS_NAME = "mcphee_voice_draft"
        const val KEY_DRAFT = "voice_draft_text"
        const val KEY_INSERT_UNCONFIRMED = "voice_draft_insert_unconfirmed"
        const val KEY_WORDS_LOST = "voice_draft_words_lost"
    }
}
