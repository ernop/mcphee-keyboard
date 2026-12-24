package com.fuseki.mcpheekeyboard.clipboard

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File

/** Lightweight downsampled thumbnail cache for clipboard image chips and drawer previews. */
object ClipThumbnailCache {
    private val cache = object : LruCache<String, Bitmap>(24) {}

    /** The thumbnail if it was decoded before; reads no file. */
    fun cached(imagePath: String, targetPx: Int): Bitmap? = cache.get(key(imagePath, targetPx))

    private fun key(imagePath: String, targetPx: Int) = "$imagePath@$targetPx"

    fun getOrDecode(imagePath: String?, targetPx: Int): Bitmap? {
        if (imagePath.isNullOrBlank()) return null
        val key = key(imagePath, targetPx)
        cache.get(key)?.let { bmp ->
            if (!bmp.isRecycled) return bmp
            cache.remove(key)
        }
        val file = File(imagePath)
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imagePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sample = 1
        val desired = targetPx.coerceAtLeast(32)
        while ((rawW / (sample * 2)) >= desired && (rawH / (sample * 2)) >= desired) {
            sample *= 2
        }
        val decoded = runCatching {
            BitmapFactory.decodeFile(
                imagePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                },
            )
        }.getOrNull() ?: return null
        cache.put(key, decoded)
        return decoded
    }
}
