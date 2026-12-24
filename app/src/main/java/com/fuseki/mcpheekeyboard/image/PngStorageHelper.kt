package com.fuseki.mcpheekeyboard.image

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import com.fuseki.mcpheekeyboard.clipboard.ClipboardRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Storage, magic-byte PNG normalization, FileProvider URI sharing, clipboard copy, and gallery
 * export helpers for handwritten and AI-generated PNG outputs.
 */
object PngStorageHelper {

    private const val TAG = "PngStorageHelper"
    private const val DIR_NAME = "handwriting_pngs"

    /** Matches multi-image-client's pre-decode 134,217,728 px safety ceiling. */
    const val MAX_IMAGE_PIXELS = 134_217_728L

    private val PNG_MAGIC = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    data class NormalizedPng(
        val pngBytes: ByteArray,
        val widthPx: Int,
        val heightPx: Int,
    )

    /** Sniffs the true raster MIME type from leading magic bytes, or null if unrecognized. */
    fun sniffImageMime(bytes: ByteArray): String? {
        if (bytes.size >= 8 && (0 until 8).all { bytes[it] == PNG_MAGIC[it] }) {
            return "image/png"
        }
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg"
        }
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp"
        }
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte()
        ) {
            return "image/gif"
        }
        if (bytes.size >= 2 &&
            bytes[0] == 'B'.code.toByte() &&
            bytes[1] == 'M'.code.toByte()
        ) {
            return "image/bmp"
        }
        return null
    }

    /** Reads `(width, height)` directly from a valid PNG IHDR chunk, or null if malformed. */
    fun parsePngDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 24 || sniffImageMime(bytes) != "image/png") return null
        if (bytes[12] != 'I'.code.toByte() ||
            bytes[13] != 'H'.code.toByte() ||
            bytes[14] != 'D'.code.toByte() ||
            bytes[15] != 'R'.code.toByte()
        ) {
            return null
        }
        val w = ((bytes[16].toInt() and 0xFF) shl 24) or
            ((bytes[17].toInt() and 0xFF) shl 16) or
            ((bytes[18].toInt() and 0xFF) shl 8) or
            (bytes[19].toInt() and 0xFF)
        val h = ((bytes[20].toInt() and 0xFF) shl 24) or
            ((bytes[21].toInt() and 0xFF) shl 16) or
            ((bytes[22].toInt() and 0xFF) shl 8) or
            (bytes[23].toInt() and 0xFF)
        if (w <= 0 || h <= 0) return null
        return w to h
    }

    /**
     * Ensures provider-returned raster bytes are emitted as a valid PNG with known dimensions.
     * - Already-PNG bytes are preserved verbatim without redundant re-encoding.
     * - Non-PNG images (JPEG from Google Nano Banana, WebP from Ideogram/BFL, etc.) are decoded
     *   under the 134 MP guard and re-encoded losslessly as PNG.
     */
    fun normalizeToPng(rawBytes: ByteArray): NormalizedPng {
        val mime = sniffImageMime(rawBytes)
            ?: throw IllegalArgumentException("Provider did not return a recognized image (size=${rawBytes.size})")
        if (mime == "image/png") {
            val dims = parsePngDimensions(rawBytes)
                ?: throw IllegalArgumentException("Provider returned a malformed PNG header")
            if (dims.first.toLong() * dims.second.toLong() > MAX_IMAGE_PIXELS) {
                throw IllegalArgumentException("Image dimensions ${dims.first}x${dims.second} exceed 134 MP safety ceiling")
            }
            return NormalizedPng(rawBytes, dims.first, dims.second)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) {
            throw IllegalArgumentException("Could not decode $mime image dimensions")
        }
        if (w.toLong() * h.toLong() > MAX_IMAGE_PIXELS) {
            throw IllegalArgumentException("Image dimensions ${w}x${h} exceed 134 MP safety ceiling")
        }
        val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: throw IllegalArgumentException("Failed to decode $mime image bytes")
        try {
            val out = ByteArrayOutputStream(rawBytes.size)
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw IllegalStateException("PNG encoding failed")
            }
            return NormalizedPng(out.toByteArray(), bitmap.width, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    /** Sanitizes filename stems strictly to `[A-Za-z0-9._-]`. */
    fun sanitizeStem(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9._-]+"), "-")
            .replace(Regex("-+\\."), ".")
            .replace(Regex("\\.-+"), ".")
            .trim('-', '.')
            .take(48)
        return cleaned.ifEmpty { "note" }
    }

    fun outputDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun savePngBytes(context: Context, pngBytes: ByteArray, stem: String): File {
        val dir = outputDir(context)
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(pngBytes)
            .take(8)
            .joinToString("") { "%02x".format(it) }
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val safeStem = sanitizeStem(stem)
        val target = File(dir, "${safeStem}_${ts}_${hash}.png")
        writeInPlace(target) { it.writeBytes(pngBytes) }
        return target
    }

    /** Puts the whole file in place, or nothing: a part left behind would keep the last free space of a full phone. */
    internal fun writeInPlace(target: File, write: (File) -> Unit) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            write(tmp)
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            tmp.delete()
        }
    }

    fun getFileProviderUri(context: Context, file: File): Uri? {
        if (!file.isFile) return null
        return runCatching {
            FileProvider.getUriForFile(
                context.applicationContext,
                "${context.applicationContext.packageName}.fileprovider",
                file,
            )
        }.onFailure { err ->
            Log.e(TAG, "PNG_FILE_PROVIDER_FAILED err=${err.javaClass.simpleName}")
        }.getOrNull()
    }

    /**
     * Copies the generated PNG URI onto the system clipboard and records it in [ClipboardRepository]
     * so it stays available in McPhee Paste History as well.
     */
    fun copyPngToClipboard(
        context: Context,
        pngFile: File,
        clipboardRepository: ClipboardRepository? = null,
    ): Boolean {
        val uri = getFileProviderUri(context, pngFile) ?: return false
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newUri(appCtx.contentResolver, "McPhee Handwritten PNG", uri)
        cm.setPrimaryClip(clip)
        if (clipboardRepository != null) {
            runCatching {
                clipboardRepository.captureCurrentClipboard(appCtx.packageName)
            }.onFailure { err ->
                Log.w(TAG, "PNG_CLIP_ARCHIVE_WARN err=${err.javaClass.simpleName}")
            }
        }
        return true
    }

    /** Builds a ready-to-launch `ACTION_SEND` chooser intent for sharing the PNG to any app. */
    fun buildShareIntent(context: Context, pngFile: File): Intent? {
        val uri = getFileProviderUri(context, pngFile) ?: return null
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, "McPhee Handwritten PNG", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share handwritten PNG")
    }

    /**
     * Exports the PNG into Android `Pictures/McPheeNotes/` via `MediaStore` so it appears in
     * Photos, syncs via Exfilac, and can be printed directly.
     */
    fun saveToPicturesGallery(context: Context, pngFile: File): Uri? {
        if (!pngFile.isFile) return null
        val resolver = context.applicationContext.contentResolver
        val fileName = pngFile.name
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/McPheeNotes",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                pngFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            } ?: throw IllegalStateException("Failed to open MediaStore output stream")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
            }
            uri
        } catch (err: Throwable) {
            Log.e(TAG, "PNG_GALLERY_SAVE_FAILED err=${err.javaClass.simpleName}")
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }
}
