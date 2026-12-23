package com.fuseki.mcpheekeyboard.knowledge

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.UserManager

/**
 * Shell-only (`android.permission.DUMP`) ContentProvider for atomic WAL-safe Layer-B personal
 * dictionary imports and on-device Contacts name synchronization via `adb shell content call`.
 *
 * Supported methods:
 * - `summary`: returns current `custom_count`, `contact_count`, `ignored_count`, `typo_count`, `shorthand_count` (snippets are shorthands).
 * - `import_words`: merges newline-separated `custom_words` and/or `contact_names` extras into
 *   [PersonalKnowledgeStore] (optional boolean `replace_contacts`).
 * - `sync_contacts`: imports person-name tokens from Android Contacts if `READ_CONTACTS` is granted,
 *   skipping spellings in the optional comma-separated `exclude` extra. Returns `ok=false` with
 *   `READ_CONTACTS_DENIED` or `CONTACTS_QUERY_FAILED` when nothing could be read.
 */
class PersonalKnowledgeSyncProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: error("PersonalKnowledgeSyncProvider has no context")
        ctx.enforceCallingPermission(Manifest.permission.DUMP, "Personal knowledge sync requires DUMP")
        val unlocked = ctx.getSystemService(UserManager::class.java)?.isUserUnlocked == true
        if (!unlocked) {
            return Bundle().apply {
                putBoolean("ok", false)
                putString("error", "USER_LOCKED")
            }
        }
        val appContext = ctx.applicationContext
        val store = PersonalKnowledgeStore.getInstance(appContext)
        return when (method) {
            METHOD_SUMMARY -> {
                val snap = store.snapshot()
                Bundle().apply {
                    putBoolean("ok", true)
                    putInt("custom_count", snap.customWords.size)
                    putInt("contact_count", snap.contactNames.size)
                    putInt("ignored_count", snap.ignoredWords.size)
                    putInt("typo_count", snap.personalTypos.size)
                    putInt("shorthand_count", snap.shorthands.size)
                }
            }
            METHOD_IMPORT_WORDS -> {
                val customList = parseWordLines(extras?.getString(EXTRA_CUSTOM_WORDS))
                val contactList = parseWordLines(extras?.getString(EXTRA_CONTACT_NAMES))
                val replaceContacts = extras?.getBoolean(EXTRA_REPLACE_CONTACTS, false) == true
                if (customList.isNotEmpty()) {
                    store.addCustomWords(customList)
                }
                if (replaceContacts) {
                    store.replaceContactNames(contactList)
                } else if (contactList.isNotEmpty()) {
                    store.addContactNames(contactList)
                }
                val snap = store.snapshot()
                Bundle().apply {
                    putBoolean("ok", true)
                    putInt("custom_submitted", customList.size)
                    putInt("contact_submitted", contactList.size)
                    putInt("custom_count", snap.customWords.size)
                    putInt("contact_count", snap.contactNames.size)
                }
            }
            METHOD_SYNC_CONTACTS -> {
                val excluded = parseWordLines(extras?.getString(EXTRA_EXCLUDE))
                    .mapTo(HashSet()) { PersonalKnowledgeNormalizer.spellingKey(it) }
                val result = ContactsNameImporter.syncFromDeviceContacts(appContext, excluded)
                val synced = result.status == ContactsNameImporter.SyncStatus.SYNCED
                Bundle().apply {
                    putBoolean("ok", synced)
                    if (!synced) putString("error", result.status.name)
                    putInt("imported_count", result.importedCount)
                    putInt("excluded_count", result.excludedCount)
                    putInt("exclude_submitted", excluded.size)
                    putInt("contact_count", result.totalContactNames)
                }
            }
            else -> Bundle().apply {
                putBoolean("ok", false)
                putString("error", "UNKNOWN_METHOD:$method")
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = throw UnsupportedOperationException("Use call() on PersonalKnowledgeSyncProvider")

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        throw UnsupportedOperationException("Use call() on PersonalKnowledgeSyncProvider")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Use call() on PersonalKnowledgeSyncProvider")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException("Use call() on PersonalKnowledgeSyncProvider")

    companion object {
        const val METHOD_SUMMARY = "summary"
        const val METHOD_IMPORT_WORDS = "import_words"
        const val METHOD_SYNC_CONTACTS = "sync_contacts"
        const val EXTRA_CUSTOM_WORDS = "custom_words"
        const val EXTRA_CONTACT_NAMES = "contact_names"
        const val EXTRA_REPLACE_CONTACTS = "replace_contacts"
        const val EXTRA_EXCLUDE = "exclude"

        internal fun parseWordLines(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            // Accept both newline-separated and comma-separated payloads (shell `content call`
            // is easiest with comma-separated tokens when no newlines are passed).
            val out = ArrayList<String>()
            for (part in raw.split('\n', ',')) {
                val trimmed = part.trim()
                if (trimmed.isNotEmpty()) out.add(trimmed)
            }
            return out
        }
    }
}
