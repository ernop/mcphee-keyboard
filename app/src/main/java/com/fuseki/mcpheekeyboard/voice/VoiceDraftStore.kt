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
    private var saved: String?
    private var savedUnconfirmed: Boolean

    init {
        val appContext = context.applicationContext
        check(!appContext.isDeviceProtectedStorage) { "Voice drafts need credential-protected storage" }
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        saved = prefs.getString(KEY_DRAFT, null)?.takeIf { it.isNotBlank() }
        savedUnconfirmed = saved != null && prefs.getBoolean(KEY_INSERT_UNCONFIRMED, false)
    }

    val draft: String? get() = saved

    /** Whether an insert of [draft] may already have reached a field (see `insertUnconfirmed`). */
    val draftInsertUnconfirmed: Boolean get() = savedUnconfirmed

    /**
     * Writes [text] (null or blank deletes the draft) with its [insertUnconfirmed] mark and returns
     * whether it reached storage. Writes are synchronous so an acknowledged delete survives a
     * process kill; an unchanged draft is not written again.
     */
    fun save(text: String?, insertUnconfirmed: Boolean = false): Boolean {
        val next = text?.takeIf { it.isNotBlank() }
        val nextUnconfirmed = next != null && insertUnconfirmed
        if (next == saved && nextUnconfirmed == savedUnconfirmed) return true
        val editor = prefs.edit()
        if (next == null) {
            editor.remove(KEY_DRAFT).remove(KEY_INSERT_UNCONFIRMED)
        } else {
            editor.putString(KEY_DRAFT, next).putBoolean(KEY_INSERT_UNCONFIRMED, nextUnconfirmed)
        }
        if (!editor.commit()) return false
        saved = next
        savedUnconfirmed = nextUnconfirmed
        return true
    }

    /** Moves a draft that builds 136 to 146 kept in device-protected storage here, then deletes that copy. */
    fun adoptLegacyDraft(prefsStore: PrefsStore) {
        val legacy = prefsStore.legacyVoiceDraft
        if (legacy != null && saved == null) {
            check(save(legacy)) { "VOICE_DRAFT_MOVE_FAILED" }
        }
        prefsStore.removeLegacyVoiceDraft()
    }

    private companion object {
        const val PREFS_NAME = "mcphee_voice_draft"
        const val KEY_DRAFT = "voice_draft_text"
        const val KEY_INSERT_UNCONFIRMED = "voice_draft_insert_unconfirmed"
    }
}
