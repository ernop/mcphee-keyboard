package com.fuseki.mcpheekeyboard.mcphee

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.io.InputStream
import java.nio.charset.Charset

/** Platform abstractions so McPheeEngine runs identically in Android IME and JVM unit tests. */
interface McPheeAssetLoader {
    fun readText(relativePath: String): String

    /**
     * Reads raw asset bytes when the file format declares its own character encoding (such as
     * Hunspell `.aff` `SET ISO8859-1` / `SET UTF-8`).
     */
    fun readBytes(relativePath: String): ByteArray = readText(relativePath).toByteArray(Charsets.UTF_8)

    companion object {
        /**
         * Reads a Hunspell `.aff`/`.dic` pair honoring the declarative `SET <encoding>` directive
         * in the `.aff` header rather than sniffing filenames.
         */
        fun readHunspellPair(
            loader: McPheeAssetLoader,
            affPath: String,
            dicPath: String,
        ): Pair<String, String> {
            val affBytes = loader.readBytes(affPath)
            val charset = HunspellDictionary.detectCharsetFromAff(affBytes)
            val affText = String(affBytes, charset)
            val dicBytes = loader.readBytes(dicPath)
            val dicText = String(dicBytes, charset)
            return affText to dicText
        }

        fun readStream(input: InputStream, relativePath: String = ""): String =
            input.bufferedReader(Charsets.UTF_8).use { it.readText() }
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

    override fun readBytes(relativePath: String): ByteArray {
        val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
        return assets.open("mcphee/$clean").use { it.readBytes() }
    }

    override fun readText(relativePath: String): String =
        String(readBytes(relativePath), Charsets.UTF_8)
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
