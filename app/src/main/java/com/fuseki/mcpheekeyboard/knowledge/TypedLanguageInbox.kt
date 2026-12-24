package com.fuseki.mcpheekeyboard.knowledge

import java.io.File
import java.nio.file.Files

/**
 * The payloads `content write .../typed_language/<request_id>` stores for
 * [PersonalKnowledgeSyncProvider.METHOD_IMPORT_TYPED_LANGUAGE], applied in the order they were written.
 * Storing one removes every other, and taking one runs its import under the same lock: an import whose
 * payload a later send removed is refused even when its call comes last (a pull stopped part-way, whose
 * adb call went on), and a send waits for an import under way, so no older import lands after a newer one.
 * Removing is what keeps that order, so a folder that cannot be listed or a file that cannot be removed
 * is an error, and nothing is stored or applied.
 */
internal class TypedLanguageInbox(private val dir: File) {

    /** The file for [requestId]'s payload, once every other payload is gone; the caller writes it. */
    fun <T> store(requestId: String, open: (File) -> T): T = synchronized(LOCK) {
        val file = file(requestId)
        val others = dir.listFiles { f -> f.name.startsWith(PREFIX) && f != file } ?: error("Cannot list $dir")
        for (other in others) Files.delete(other.toPath())
        open(file)
    }

    /** [apply] on [requestId]'s payload, which is removed whatever the outcome; null when it is gone. */
    fun <T> take(requestId: String?, apply: (ByteArray) -> T): T? = synchronized(LOCK) {
        val file = file(requestId)
        if (!file.exists()) return null
        val bytes = try {
            file.readBytes()
        } finally {
            Files.delete(file.toPath())
        }
        apply(bytes)
    }

    private fun file(requestId: String?): File {
        require(requestId != null && REQUEST_ID.matches(requestId)) { "Invalid request id" }
        return File(dir, "$PREFIX$requestId.json")
    }

    private companion object {
        /** One for the process: the provider's binder threads and any instance share it. */
        val LOCK = Any()
        const val PREFIX = "typed-language-"
        val REQUEST_ID = Regex("[0-9a-f]{24}")
    }
}
