package com.fuseki.mcpheekeyboard.voice

import android.content.Context
import android.content.SharedPreferences
import com.fuseki.mcpheekeyboard.PrefsStore

/**
 * The unsent voice draft. Dictated prose lives in credential-protected storage, which no one can
 * read until the user first unlocks the device; opening this store before then throws.
 */
class VoiceDraftStore(context: Context, prefsStore: PrefsStore) {

    private val prefs: SharedPreferences

    init {
        val appContext = context.applicationContext
        check(!appContext.isDeviceProtectedStorage) { "Voice drafts need credential-protected storage" }
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val legacy = prefsStore.legacyVoiceDraft
        if (legacy != null && draft == null) {
            check(prefs.edit().putString(KEY_DRAFT, legacy).commit()) { "VOICE_DRAFT_MOVE_FAILED" }
        }
        prefsStore.removeLegacyVoiceDraft()
    }

    var draft: String?
        get() = prefs.getString(KEY_DRAFT, null)?.takeIf { it.isNotBlank() }
        set(value) {
            val editor = prefs.edit()
            if (value.isNullOrBlank()) editor.remove(KEY_DRAFT) else editor.putString(KEY_DRAFT, value)
            editor.apply()
        }

    private companion object {
        const val PREFS_NAME = "mcphee_voice_draft"
        const val KEY_DRAFT = "voice_draft_text"
    }
}
