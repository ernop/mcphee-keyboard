package com.fuseki.mcpheekeyboard.board

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.KeyboardView
import java.io.IOException

/**
 * Preview and confirmation screen for `mcphee-keyboard://board#<base64url>` links
 * (opened from the browser layout explorer or `scripts/send-board.sh`). Nothing is saved
 * until the user confirms.
 */
class BoardImportActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsStore(this)
        renderIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        renderIntent(intent)
    }

    private fun renderIntent(intent: Intent?) {
        val fragment = intent?.data?.fragment
        val reading = BoardFile.readLink(fragment)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }

        val title = TextView(this).apply {
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#111827"))
        }
        val subtitle = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#4B5563"))
            setPadding(0, dp(6), 0, dp(14))
        }
        root.addView(title)
        root.addView(subtitle)

        when (reading) {
            is BoardReading.Refused -> {
                title.text = "Board link could not be loaded"
                subtitle.text = reading.why
                val closeBtn = Button(this).apply {
                    text = "Close"
                    setOnClickListener { finish() }
                }
                root.addView(closeBtn)
            }
            is BoardReading.Good -> {
                val board = reading.board
                val replaces = BoardFiles.designs.any { it.id == board.id }
                val letterKeys = board.keys.count { it.letters.isNotEmpty() }
                title.text = "${board.name} (${board.code})"
                subtitle.text = buildString {
                    append("$letterKeys letter keys · ${board.keys.size} total keys · height ${board.height}")
                    append("\nID: ${board.id}")
                    if (replaces) append("\nReplaces saved board with the same ID")
                }

                val preview = KeyboardView(this).apply {
                    setLayout(KeyboardLayout.QWERTY)
                    setHeightScale(prefs.heightPreset.scale)
                    setNumberRowEnabled(prefs.numberRowEnabled)
                    setAlphabeticalWithinKey(prefs.alphabeticalWithinKey)
                    setSpreadKeyLetters(prefs.spreadKeyLetters)
                    setVowelAccentEnabled(prefs.vowelAccentEnabled)
                    setMuteRareLetters(prefs.muteRareLetters)
                    setAlwaysUppercaseKeys(prefs.alwaysUppercaseKeys)
                    setQwertyDesign(PrefsStore.QwertyDesign.of(board))
                }
                root.addView(
                    preview,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(18) },
                )

                val errorLine = TextView(this).apply {
                    textSize = 14f
                    setTextColor(Color.parseColor("#B91C1C"))
                    setPadding(0, 0, 0, dp(10))
                }
                root.addView(errorLine)

                fun saveBoard(useImmediately: Boolean) {
                    try {
                        prefs.addBoard(board)
                        if (useImmediately) {
                            prefs.qwertyDesign = PrefsStore.QwertyDesign.of(board)
                        }
                        Toast.makeText(
                            this,
                            if (useImmediately) "Saved and switched to ${board.name}" else "Saved ${board.name}",
                            Toast.LENGTH_SHORT,
                        ).show()
                        finish()
                    } catch (failure: IOException) {
                        errorLine.text = "Not saved: ${failure.message ?: "storage write failed"}"
                    } catch (failure: IllegalStateException) {
                        errorLine.text = "Not saved: ${failure.message ?: "invalid board state"}"
                    }
                }

                val actions = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                }
                val cancelBtn = Button(this).apply {
                    text = "Cancel"
                    setOnClickListener { finish() }
                }
                val saveBtn = Button(this).apply {
                    text = "Save"
                    setOnClickListener { saveBoard(useImmediately = false) }
                }
                val saveUseBtn = Button(this).apply {
                    text = "Save and use"
                    setOnClickListener { saveBoard(useImmediately = true) }
                }
                val btnParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(8) }
                actions.addView(cancelBtn)
                actions.addView(saveBtn, btnParams)
                actions.addView(saveUseBtn, btnParams)
                root.addView(actions)
            }
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
    }
}
