package com.fuseki.mcpheekeyboard.knowledge

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.UserManager
import java.io.File
import java.security.MessageDigest

/**
 * Shell-only (`android.permission.DUMP`) ContentProvider for atomic WAL-safe Layer-B personal
 * dictionary imports and on-device Contacts name synchronization via `adb shell content call`.
 *
 * Supported methods:
 * - `summary`: returns current `custom_count`, `contact_count`, `ignored_count`, `typo_count`, `shorthand_count` (snippets are shorthands).
 * - `import_words`: merges newline-separated `contact_names` into [PersonalKnowledgeStore]
 *   (optional boolean `replace_contacts`).
 * - `import_typed_language`: replaces the last [TypedLanguageImport] with the payload that
 *   `content write --uri content://<authority>/typed_language/<request_id>` just stored, once its
 *   `sha256` extra matches. The payload file is removed whatever the outcome.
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
                val contactList = parseWordLines(extras?.getString(EXTRA_CONTACT_NAMES))
                val replaceContacts = extras?.getBoolean(EXTRA_REPLACE_CONTACTS, false) == true
                if (replaceContacts) {
                    store.replaceContactNames(contactList)
                } else if (contactList.isNotEmpty()) {
                    store.addContactNames(contactList)
                }
                val snap = store.snapshot()
                Bundle().apply {
                    putBoolean("ok", true)
                    putInt("contact_submitted", contactList.size)
                    putInt("custom_count", snap.customWords.size)
                    putInt("contact_count", snap.contactNames.size)
                }
            }
            METHOD_EDIT_WORDS -> {
                val remove = parseWordLines(extras?.getString(EXTRA_REMOVE))
                val save = parseWordLines(extras?.getString(EXTRA_SAVE))
                val before = store.snapshot().customWords
                val absent = remove.filter { PersonalKnowledgeNormalizer.spellingKey(it) !in before }
                require(absent.isEmpty()) { "Not saved, so not removed: $absent" }
                remove.forEach { store.removeCustomWord(it) }
                save.forEach { store.addCustomWord(it) }
                Bundle().apply {
                    putBoolean("ok", true)
                    putInt("removed", remove.size)
                    putInt("saved", save.size)
                    putInt("custom_count", store.snapshot().customWords.size)
                }
            }
            METHOD_IMPORT_TYPED_LANGUAGE -> importTypedLanguage(
                appContext,
                store,
                requestId = extras?.getString(EXTRA_REQUEST_ID),
                sha256 = extras?.getString(EXTRA_SHA256),
            )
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

    /** Stores a payload under its request id for [METHOD_IMPORT_TYPED_LANGUAGE]; nothing can read it back. */
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: error("PersonalKnowledgeSyncProvider has no context")
        ctx.enforceCallingPermission(Manifest.permission.DUMP, "Personal knowledge sync requires DUMP")
        val segments = uri.pathSegments
        require(mode.startsWith("w") && segments.size == 2 && segments[0] == PATH_TYPED_LANGUAGE) {
            "Expected a write to $PATH_TYPED_LANGUAGE/<request_id>"
        }
        check(ctx.getSystemService(UserManager::class.java)?.isUserUnlocked == true) { "USER_LOCKED" }
        // A send cut off before its import left its file; it can no longer be asked for.
        ctx.cacheDir.listFiles { f -> f.name.startsWith(PAYLOAD_PREFIX) }?.forEach { it.delete() }
        return ParcelFileDescriptor.open(
            payloadFile(ctx.applicationContext, segments[1]),
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
        )
    }

    private fun payloadFile(appContext: Context, requestId: String?): File {
        require(requestId != null && REQUEST_ID.matches(requestId)) { "Invalid request id" }
        return File(appContext.cacheDir, "$PAYLOAD_PREFIX$requestId.json")
    }

    private fun importTypedLanguage(
        appContext: Context,
        store: PersonalKnowledgeStore,
        requestId: String?,
        sha256: String?,
    ): Bundle {
        val file = payloadFile(appContext, requestId)
        val bytes = try {
            file.readBytes()
        } finally {
            file.delete()
        }
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(actual == sha256) { "Typed language payload is incomplete" }
        val import = TypedLanguageImport.parse(String(bytes, Charsets.UTF_8))
        val snap = store.replaceTypedLanguage(import)
        return Bundle().apply {
            putBoolean("ok", true)
            putInt("words_submitted", import.words.size)
            putInt("custom_count", snap.customWords.size)
            putInt("counted_words", import.counts.words.size)
            putInt("counted_pairs", import.counts.pairs.values.sumOf { it.size })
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
        private const val PAYLOAD_PREFIX = "typed-language-"
        private val REQUEST_ID = Regex("[0-9a-f]{24}")
        const val METHOD_SUMMARY = "summary"
        const val METHOD_IMPORT_WORDS = "import_words"
        const val METHOD_SYNC_CONTACTS = "sync_contacts"
        const val METHOD_EDIT_WORDS = "edit_words"
        const val EXTRA_REMOVE = "remove"
        const val EXTRA_SAVE = "save"
        const val METHOD_IMPORT_TYPED_LANGUAGE = "import_typed_language"
        const val PATH_TYPED_LANGUAGE = "typed_language"
        const val EXTRA_REQUEST_ID = "request_id"
        const val EXTRA_SHA256 = "sha256"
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
