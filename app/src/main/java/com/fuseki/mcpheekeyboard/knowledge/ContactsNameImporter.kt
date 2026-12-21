package com.fuseki.mcpheekeyboard.knowledge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.text.Normalizer
import java.util.Locale

/**
 * Extracts clean personal name tokens from Android Contacts (`StructuredName` and `Nickname`)
 * for Layer-B [PersonalKnowledgeStore.contact_names].
 *
 * Pure-Kotlin token parsing lives in [extractNameTokens] for direct JVM unit testing.
 */
object ContactsNameImporter {

    enum class SyncStatus { SYNCED, READ_CONTACTS_DENIED, CONTACTS_QUERY_FAILED }

    data class SyncResult(
        val status: SyncStatus,
        val importedCount: Int,
        val excludedCount: Int,
        val totalContactNames: Int,
    )

    fun hasContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Reads given, middle, family, display, and nickname fields from Android Contacts and merges
     * the normalized person-name tokens into [PersonalKnowledgeStore], skipping [excludedLower]
     * spellings. Existing entries are never removed.
     */
    fun syncFromDeviceContacts(context: Context, excludedLower: Set<String>): SyncResult {
        val appContext = context.applicationContext
        val store = PersonalKnowledgeStore.getInstance(appContext)
        if (!hasContactsPermission(appContext)) {
            return SyncResult(SyncStatus.READ_CONTACTS_DENIED, 0, 0, store.snapshot().contactNames.size)
        }
        val rawStrings = ArrayList<String>(256)
        val projection = arrayOf(
            ContactsContract.Data.MIMETYPE,
            ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME,
            ContactsContract.CommonDataKinds.StructuredName.MIDDLE_NAME,
            ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME,
            ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Nickname.NAME,
        )
        val selection = "${ContactsContract.Data.MIMETYPE} IN (?, ?)"
        val selectionArgs = arrayOf(
            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE,
        )
        // A null cursor means the Contacts provider could not answer, not that it is empty.
        val queried = appContext.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            null,
        ) ?: return SyncResult(SyncStatus.CONTACTS_QUERY_FAILED, 0, 0, store.snapshot().contactNames.size)
        queried.use { cursor ->
            val mimeIdx = cursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
            val givenIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME)
            val middleIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredName.MIDDLE_NAME)
            val familyIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME)
            val displayIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME)
            val nickIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Nickname.NAME)
            while (cursor.moveToNext()) {
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                if (mime == ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE) {
                    val given = if (givenIdx >= 0) cursor.getString(givenIdx) else null
                    val middle = if (middleIdx >= 0) cursor.getString(middleIdx) else null
                    val family = if (familyIdx >= 0) cursor.getString(familyIdx) else null
                    val display = if (displayIdx >= 0) cursor.getString(displayIdx) else null
                    var addedStructured = false
                    if (!given.isNullOrBlank()) {
                        rawStrings.add(given)
                        addedStructured = true
                    }
                    if (!middle.isNullOrBlank()) {
                        rawStrings.add(middle)
                        addedStructured = true
                    }
                    if (!family.isNullOrBlank()) {
                        rawStrings.add(family)
                        addedStructured = true
                    }
                    if (!addedStructured && !display.isNullOrBlank()) {
                        rawStrings.add(display)
                    }
                } else if (mime == ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE) {
                    val nick = if (nickIdx >= 0) cursor.getString(nickIdx) else null
                    if (!nick.isNullOrBlank()) rawStrings.add(nick)
                }
            }
        }

        val all = extractNameTokens(rawStrings)
        val tokens = withoutExcluded(all, excludedLower)
        val snap = store.addContactNames(tokens)
        return SyncResult(
            status = SyncStatus.SYNCED,
            importedCount = tokens.size,
            excludedCount = all.size - tokens.size,
            totalContactNames = snap.contactNames.size,
        )
    }

    /** Drops tokens whose lowercase spelling is in [excludedLower]. */
    fun withoutExcluded(tokens: List<String>, excludedLower: Set<String>): List<String> =
        tokens.filter { PersonalKnowledgeNormalizer.spellingKey(it) !in excludedLower }

    /**
     * Extracts clean, ASCII-typable single-word person name tokens from raw contact fields.
     * Drops emails, phone numbers, single-letter initials, business suffixes, and generic labels.
     */
    fun extractNameTokens(rawValues: Iterable<String>): List<String> {
        val byLower = LinkedHashMap<String, String>()
        for (raw in rawValues) {
            if (raw.isBlank()) continue
            val folded = foldToAsciiLetters(raw)
            val parts = SPLIT_RE.split(folded)
            for (part in parts) {
                if (part.isEmpty()) continue
                if ('@' in part || part.any { it.isDigit() }) continue
                val cleaned = part.trim('\'', '.', '-', '_')
                if (cleaned.length < 2 || cleaned.length > 24) continue
                if (!isValidNameToken(cleaned)) continue
                val low = cleaned.lowercase(Locale.US)
                if (low in NOISE_TOKENS) continue
                val canonical = canonicalizeNameCase(cleaned)
                val existing = byLower[low]
                if (existing == null || (!hasInternalMixedCase(existing) && hasInternalMixedCase(canonical))) {
                    byLower[low] = canonical
                }
            }
        }
        return byLower.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    private fun foldToAsciiLetters(raw: String): String {
        val normalized = Normalizer.normalize(raw.replace('\u2019', '\''), Normalizer.Form.NFKD)
        val sb = StringBuilder(normalized.length)
        for (ch in normalized) {
            val type = Character.getType(ch)
            if (type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt()
            ) {
                continue
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun isValidNameToken(token: String): Boolean {
        var letters = 0
        var apostrophes = 0
        for (i in token.indices) {
            val c = token[i]
            when {
                c in 'a'..'z' || c in 'A'..'Z' -> letters++
                c == '\'' -> {
                    apostrophes++
                    if (apostrophes > 1 || i == 0 || i == token.lastIndex) return false
                }
                else -> return false
            }
        }
        return letters >= 2
    }

    private fun canonicalizeNameCase(token: String): String {
        val hasUpper = token.any { it in 'A'..'Z' }
        val hasLower = token.any { it in 'a'..'z' }
        if (hasUpper && hasLower) {
            // Preserve intentional internal casing ("McDonald", "O'Brien", "DeVito").
            return if (token[0] in 'a'..'z') {
                token[0].uppercaseChar() + token.substring(1)
            } else {
                token
            }
        }
        val low = token.lowercase(Locale.US)
        val ap = low.indexOf('\'')
        return if (ap in 1..2 && ap + 1 < low.length) {
            low[0].uppercaseChar() + low.substring(1, ap + 1) +
                low[ap + 1].uppercaseChar() + low.substring(ap + 2)
        } else {
            low[0].uppercaseChar() + low.substring(1)
        }
    }

    private fun hasInternalMixedCase(token: String): Boolean {
        for (i in 1 until token.length) {
            if (token[i] in 'A'..'Z') return true
        }
        return false
    }

    private val SPLIT_RE = Regex("[\\s,/()\\[\\]{}|;:+\"\\\\-]+")

    private val NOISE_TOKENS = hashSetOf(
        "mr", "mrs", "ms", "miss", "dr", "prof", "rev", "jr", "sr", "ii", "iii", "iv",
        "phd", "md", "dds", "esq", "inc", "llc", "ltd", "corp", "co", "pllc",
        "the", "and", "for", "of", "in", "at", "on", "to", "by", "from", "with",
        "de", "la", "el", "del", "van", "von", "st", "san", "los", "las",
        "mom", "dad", "home", "work", "cell", "mobile", "office", "fax", "main",
        "other", "unknown", "spam", "scam", "voicemail", "emergency", "ice",
        "doctor", "dentist", "dental", "medical", "clinic", "hospital", "pharmacy",
        "hotel", "bank", "airport", "school", "church", "police", "service", "services",
        "support", "delivery", "customer", "pizza", "auto", "repair", "insurance",
        "realtor", "plumber", "electric", "store", "market", "shop", "cafe", "bar",
        "grill", "restaurant", "group", "team", "center", "centre", "club", "apt",
        "suite", "unit", "room", "floor", "new", "old", "my", "our", "your",
    )
}
