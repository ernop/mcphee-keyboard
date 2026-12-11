package com.fuseki.mcpheekeyboard.mcphee

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.io.InputStream
import java.nio.charset.Charset

/** Platform abstractions so McPheeEngine runs identically in Android IME and JVM unit tests. */
interface McPheeAssetLoader {
    fun readText(relativePath: String): String

    companion object {
        fun charsetForAsset(relativePath: String): Charset {
            val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
            return if (clean == "vendor/typo/en_US.aff" || clean == "vendor/typo/en_US.dic") {
                Charsets.ISO_8859_1
            } else {
                Charsets.UTF_8
            }
        }

        fun readStream(input: InputStream, relativePath: String): String =
            input.bufferedReader(charsetForAsset(relativePath)).use { it.readText() }
    }
}

interface McPheeStorage {
    fun getItem(key: String): String?
    fun setItem(key: String, value: String)
    fun removeItem(key: String)
}

interface McPheeLogger {
    fun info(msg: String)
    fun error(msg: String, t: Throwable? = null)
}

class AndroidMcPheeAssetLoader(context: Context) : McPheeAssetLoader {
    private val assets = context.assets

    override fun readText(relativePath: String): String {
        val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
        val path = if (relativePath == "mcphee_bridge.js") {
            "mcphee_bridge.js"
        } else {
            "mcphee/$clean"
        }
        return McPheeAssetLoader.readStream(assets.open(path), relativePath)
    }
}

class SharedPreferencesMcPheeStorage(
    private val prefs: SharedPreferences,
) : McPheeStorage {
    override fun getItem(key: String): String? = prefs.getString(key, null)

    override fun setItem(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun removeItem(key: String) {
        prefs.edit().remove(key).apply()
    }
}

class AndroidMcPheeLogger : McPheeLogger {
    override fun info(msg: String) {
        Log.i(TAG, msg)
    }

    override fun error(msg: String, t: Throwable?) {
        if (t != null) {
            Log.e(TAG, msg, t)
        } else {
            Log.e(TAG, msg)
        }
    }

    companion object {
        private const val TAG = "McPheeEngine"
    }
}
