package com.fuseki.mcpheekeyboard.writing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.image.HandwritingHandoff
import com.fuseki.mcpheekeyboard.image.HandwritingOutputActivity
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeStore
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.mcphee.SpaceCleaner
import com.fuseki.mcpheekeyboard.storingScope
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineHolder
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen Writing & Color-Review App Mode ("McPhee Writer").
 *
 * Gives Ernest full ownership of the top screen canvas above the keyboard with live color-coded
 * McPhee/Harper issue highlights and word-origin coloring, interactive 1-tap fix inspection,
 * direct Send Back / Share / Copy output to other apps, and an opt-in local digital Writing Archive.
 */
class WritingComposerActivity : AppCompatActivity() {

    private class WriterBgSpan(color: Int) : BackgroundColorSpan(color)
    private class WriterUlSpan : UnderlineSpan()

    private class CaretEditText(context: Context) : EditText(context) {
        var onSelectionMoved: ((Int, Int) -> Unit)? = null
        override fun onSelectionChanged(selStart: Int, selEnd: Int) {
            super.onSelectionChanged(selStart, selEnd)
            onSelectionMoved?.invoke(selStart, selEnd)
        }
    }

    private val scope = storingScope()
    private lateinit var prefsStore: PrefsStore
    private lateinit var archiveStore: WritingArchiveStore

    private var launchCtx: WriterHandoff.LaunchContext? = null
    private var draft = WriterDraftSession()
    private var activeProfile: String = PrefsStore.PROFILE_STANDARD
    private var highlightMode: WritingHighlightMode = WritingHighlightMode.ISSUES
    private var showingArchive: Boolean = false

    private var findings: WriterFindings? = null
    private var analyzeJob: Job? = null
    private var autoArchiveJob: Job? = null
    private var suppressTextWatcher: Boolean = false

    private val density by lazy { resources.displayMetrics.density }
    private val bgPage by lazy { ContextCompat.getColor(this, R.color.keyboard_background) }
    private val bgBar by lazy { ContextCompat.getColor(this, R.color.toolbar_background) }
    private val cardColor by lazy { ContextCompat.getColor(this, R.color.key_background) }
    private val specialColor by lazy { ContextCompat.getColor(this, R.color.key_special_background) }
    private val accentColor by lazy { ContextCompat.getColor(this, R.color.key_action_background) }
    private val borderColor by lazy { ContextCompat.getColor(this, R.color.key_border) }
    private val textPrimary by lazy { ContextCompat.getColor(this, R.color.text_primary) }
    private val textSecondary by lazy { ContextCompat.getColor(this, R.color.text_secondary) }
    private val textOnAccent by lazy { ContextCompat.getColor(this, R.color.text_on_accent) }
    private val errColor by lazy { ContextCompat.getColor(this, R.color.error) }
    private val okColor by lazy { ContextCompat.getColor(this, R.color.success) }

    // Semantic highlight colors (soft light-mode tints that keep dark ink crisp and readable)
    private val hlSpelling = Color.argb(95, 239, 68, 68)
    private val hlUnknown = Color.argb(80, 59, 130, 246)
    private val hlGrammar = Color.argb(95, 245, 158, 11)
    private val hlRepeat = Color.argb(90, 168, 85, 247)
    private val hlSpacing = Color.argb(90, 20, 184, 166)
    private val hlGermanic = Color.argb(72, 234, 179, 8)
    private val hlRomance = Color.argb(72, 59, 130, 246)
    private val hlGreek = Color.argb(72, 16, 185, 129)
    private val hlOther = Color.argb(72, 139, 92, 246)

    private lateinit var sendBackBtn: TextView
    private lateinit var statsBadge: TextView
    private lateinit var archiveTabBtn: TextView
    private lateinit var archiveTabBg: GradientDrawable
    private lateinit var undoBtn: TextView

    private val modeBtns = LinkedHashMap<WritingHighlightMode, Pair<TextView, GradientDrawable>>()
    private lateinit var autoArchiveToggleBtn: TextView
    private lateinit var autoArchiveToggleBg: GradientDrawable
    private lateinit var legendRow: TextView

    private lateinit var editorScroll: ScrollView
    private lateinit var editor: CaretEditText
    private lateinit var inspectorBar: LinearLayout
    private lateinit var inspectorLabel: TextView
    private lateinit var inspectorChipsRow: LinearLayout

    private lateinit var archiveContainer: LinearLayout
    private lateinit var archiveSearchInput: EditText
    private lateinit var archiveListContainer: LinearLayout
    private lateinit var archiveStatusText: TextView

    private val exportMarkdownLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        scope.launch {
            val md = withContext(Dispatchers.IO) {
                WritingArchiveHelper.exportMarkdown(archiveStore.listEntries(limit = 5_000))
            }
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(md.toByteArray(Charsets.UTF_8))
                    }
                    true
                }.getOrDefault(false)
            }
            Toast.makeText(
                this@WritingComposerActivity,
                if (ok) "Exported writing archive (.md)" else "Export failed",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        prefsStore = PrefsStore(this)
        archiveStore = WritingArchiveStore.getInstance(this)

        val restored = savedInstanceState != null
        if (restored) {
            if (savedInstanceState.getBoolean(STATE_HAS_HOST, false)) {
                launchCtx = WriterHandoff.LaunchContext(
                    hostPackage = savedInstanceState.getString(STATE_HOST_PACKAGE),
                    hostFieldId = savedInstanceState.getInt(STATE_HOST_FIELD_ID, 0),
                    originalText = savedInstanceState.getString(STATE_ORIGINAL_TEXT).orEmpty(),
                    caretStart = savedInstanceState.getInt(STATE_CARET_START, 0),
                    caretEnd = savedInstanceState.getInt(STATE_CARET_END, 0),
                    profile = savedInstanceState.getString(STATE_PROFILE) ?: prefsStore.defaultProfile,
                )
            }
            draft = WriterDraftSession(savedInstanceState.draftEntry(STATE_DRAFT_KEY, STATE_DRAFT_ID))
            savedInstanceState.getString(STATE_UNDO_TEXT)?.let {
                val otherDraft = savedInstanceState.getBoolean(STATE_UNDO_OTHER_DRAFT, false)
                draft.restoreUndo(
                    text = it,
                    owner = if (otherDraft) savedInstanceState.draftEntry(STATE_UNDO_DRAFT_KEY, STATE_UNDO_DRAFT_ID) else null,
                )
            }
            activeProfile = savedInstanceState.getString(STATE_PROFILE) ?: prefsStore.defaultProfile
            highlightMode = runCatching {
                WritingHighlightMode.valueOf(savedInstanceState.getString(STATE_HIGHLIGHT_MODE).orEmpty())
            }.getOrDefault(WritingHighlightMode.ISSUES)
            showingArchive = savedInstanceState.getBoolean(STATE_SHOWING_ARCHIVE, false)
        } else {
            launchCtx = WriterHandoff.consumeLaunchContext()
            activeProfile = launchCtx?.profile ?: prefsStore.defaultProfile
        }
        McPheeRuntimeHolder.ensureStarted(this, activeProfile)

        val root = buildUi()
        setContentView(root)

        val initialText = if (restored) {
            savedInstanceState.getString(STATE_EDITOR_TEXT).orEmpty()
        } else {
            launchCtx?.originalText ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        }
        if (initialText.isNotEmpty()) {
            suppressTextWatcher = true
            editor.setText(initialText)
            val endCaret = if (restored) {
                savedInstanceState.getInt(STATE_SEL_END, initialText.length).coerceIn(0, initialText.length)
            } else {
                (launchCtx?.caretEnd ?: initialText.length).coerceIn(0, initialText.length)
            }
            editor.setSelection(endCaret)
            suppressTextWatcher = false
        }
        if (!restored && launchCtx != null) offerUndeliveredDraft()
        if (draft.undoText != null) {
            undoBtn.visibility = View.VISIBLE
        }
        if (showingArchive) {
            toggleArchiveView(true)
        }

        updateModePills()
        updateArchiveTogglePill()
        updateStatsBadge()
        refreshArchiveBadgeAsync()
        scheduleAnalysis(delayMs = 50L)

        editor.post {
            editor.requestFocus()
            val imm = getSystemService(InputMethodManager::class.java)
            imm?.showSoftInput(editor, 0)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val freshCtx = WriterHandoff.consumeLaunchContext()
        // A share carries EXTRA_TEXT, possibly empty. An intent with neither is a plain resume.
        val shared = if (intent.hasExtra(Intent.EXTRA_TEXT)) {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        } else {
            null
        }
        if (freshCtx == null && shared == null) return
        if (showingArchive) toggleArchiveView(false)
        // The new text is analyzed under its own app's profile. It is put in while the old
        // destination is still set, so a waiting save keeps the old draft's app.
        if (freshCtx != null) activeProfile = freshCtx.profile
        if (freshCtx != null) {
            replaceDraft(freshCtx.originalText, freshCtx.caretEnd, draftId = null)
        } else {
            replaceDraft(shared.orEmpty(), shared.orEmpty().length, draftId = null)
        }
        launchCtx = freshCtx
        sendBackBtn.text = if (freshCtx != null) "Send Back" else "Close"
        if (freshCtx != null) offerUndeliveredDraft()
    }

    /**
     * Puts [text] in the editor as a new draft. The previous draft stays one Undo away, an
     * automatic archive save still waiting runs first, and the archive session advances so a save
     * still in flight cannot attach its entry to the new draft.
     */
    private fun replaceDraft(text: String, caret: Int, draftId: Long?) {
        flushWaitingArchiveSave()
        draft.replace(editor.text?.toString().orEmpty(), text, draftId)
        undoBtn.visibility = if (draft.undoText != null) View.VISIBLE else View.GONE
        suppressTextWatcher = true
        editor.setText(text)
        editor.setSelection(caret.coerceIn(0, text.length))
        suppressTextWatcher = false
        updateStatsBadge()
        scheduleAnalysis(delayMs = 0L)
    }

    /** A saved draft entry; state saved before drafts had keys gets a new key. */
    private fun Bundle.draftEntry(keyName: String, idName: String): WriterDraftSession.Entry {
        val id = getLong(idName, -1L).takeIf { it > 0L }
        return getString(keyName)?.let { WriterDraftSession.Entry(key = it, id = id) } ?: WriterDraftSession.Entry(id = id)
    }

    /** A bound launch keeps a sent-back draft that has not reached its field one Undo away. */
    private fun offerUndeliveredDraft() {
        val pending = WriterHandoff.peekPendingReturn() ?: return
        if (draft.offerOtherDraft(pending.editedText, pending.draftEntry, editor.text?.toString().orEmpty())) {
            undoBtn.visibility = View.VISIBLE
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val txt = editor.text?.toString().orEmpty()
        outState.putString(STATE_EDITOR_TEXT, txt)
        outState.putInt(STATE_SEL_END, editor.selectionEnd.coerceIn(0, txt.length))
        outState.putString(STATE_DRAFT_KEY, draft.entry.key)
        outState.putLong(STATE_DRAFT_ID, draft.draftId ?: -1L)
        outState.putString(STATE_PROFILE, activeProfile)
        outState.putString(STATE_HIGHLIGHT_MODE, highlightMode.name)
        outState.putBoolean(STATE_SHOWING_ARCHIVE, showingArchive)
        draft.undoText?.let { outState.putString(STATE_UNDO_TEXT, it) }
        draft.undoEntry?.let {
            outState.putString(STATE_UNDO_DRAFT_KEY, it.key)
            outState.putLong(STATE_UNDO_DRAFT_ID, it.id ?: -1L)
        }
        outState.putBoolean(STATE_UNDO_OTHER_DRAFT, draft.undoIsOtherDraft)
        val ctx = launchCtx
        outState.putBoolean(STATE_HAS_HOST, ctx != null)
        if (ctx != null) {
            outState.putString(STATE_HOST_PACKAGE, ctx.hostPackage)
            outState.putInt(STATE_HOST_FIELD_ID, ctx.hostFieldId)
            outState.putString(STATE_ORIGINAL_TEXT, ctx.originalText)
            outState.putInt(STATE_CARET_START, ctx.caretStart)
            outState.putInt(STATE_CARET_END, ctx.caretEnd)
        }
    }

    override fun onPause() {
        super.onPause()
        autoArchiveJob?.cancel()
        if (prefsStore.writingArchiveEnabled) {
            saveDraftNow(showToast = false, requireAutoEnabled = true)
        }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgPage)
            fitsSystemWindows = true
        }

        // --- Top Action Bar ---
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgBar)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        val hasHost = launchCtx != null
        val (backView, _) = makePill(
            label = if (hasHost) "Send Back" else "Close",
            bgColor = if (hasHost) accentColor else specialColor,
            fgColor = if (hasHost) textOnAccent else textPrimary,
            bold = true,
            stroke = if (hasHost) null else borderColor,
        ) {
            if (launchCtx != null) sendBackToHostApp() else finishAndRemoveTask()
        }
        sendBackBtn = backView
        topBar.addView(sendBackBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)).apply {
            marginEnd = dp(6)
        })

        statsBadge = TextView(this).apply {
            textSize = 12f
            setTextColor(textSecondary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        topBar.addView(statsBadge, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(4)
        })

        val (undoView, _) = makePill("Undo", specialColor, textPrimary, bold = false, stroke = borderColor) {
            performUndo()
        }
        undoBtn = undoView.apply { visibility = View.GONE }
        topBar.addView(undoBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginEnd = dp(4)
        })

        val (archView, archBg) = makePill("Archive", cardColor, textPrimary, bold = false, stroke = borderColor) {
            toggleArchiveView(!showingArchive)
        }
        archiveTabBtn = archView
        archiveTabBg = archBg
        topBar.addView(archiveTabBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginEnd = dp(4)
        })

        val (pngView, _) = makePill("PNG", specialColor, textPrimary, bold = true, stroke = borderColor) {
            openHandwritingStudio()
        }
        topBar.addView(pngView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginEnd = dp(4)
        })

        val (copyView, _) = makePill("Copy", cardColor, textPrimary, bold = false, stroke = borderColor) {
            copyCurrentText()
        }
        topBar.addView(copyView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginEnd = dp(4)
        })

        val (shareView, _) = makePill("Share", accentColor, textOnAccent, bold = true, stroke = null) {
            shareCurrentText()
        }
        topBar.addView(shareView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)))
        root.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // --- Highlight Lens & Quick Review Tools Bar ---
        val lensRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        for (mode in WritingHighlightMode.entries) {
            val pair = makePill(mode.label, cardColor, textPrimary, bold = false, stroke = borderColor) {
                highlightMode = mode
                updateModePills()
                applyHighlightsToEditor()
                updateLegendText()
                if (findings.lacks(mode, editor.text)) scheduleAnalysis(delayMs = 0L)
            }
            modeBtns[mode] = pair
            lensRow.addView(pair.first, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply {
                marginEnd = dp(4)
            })
        }

        val (fixAllView, _) = makePill("Fix All", specialColor, textPrimary, bold = true, stroke = borderColor) {
            runFixAll()
        }
        lensRow.addView(fixAllView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply {
            marginEnd = dp(4)
        })

        val (spacesView, _) = makePill("Spaces", specialColor, textPrimary, bold = false, stroke = borderColor) {
            runSpaceClean()
        }
        lensRow.addView(spacesView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply {
            marginEnd = dp(4)
        })

        val (autoArchView, autoArchBg) = makePill("Archive: OFF", cardColor, textSecondary, bold = false, stroke = borderColor) {
            val next = !prefsStore.writingArchiveEnabled
            prefsStore.writingArchiveEnabled = next
            updateArchiveTogglePill()
            if (next) {
                saveDraftNow(showToast = false, requireAutoEnabled = true)
                Toast.makeText(this, "Writing auto-archive ON", Toast.LENGTH_SHORT).show()
            } else {
                autoArchiveJob?.cancel()
                autoArchiveJob = null
                Toast.makeText(this, "Writing auto-archive OFF", Toast.LENGTH_SHORT).show()
            }
        }
        autoArchiveToggleBtn = autoArchView
        autoArchiveToggleBg = autoArchBg
        lensRow.addView(autoArchiveToggleBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)))

        val lensScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(bgBar)
            addView(lensRow)
        }
        root.addView(lensScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Color legend line
        legendRow = TextView(this).apply {
            textSize = 11f
            setTextColor(textSecondary)
            setBackgroundColor(bgPage)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(legendRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // --- Full-Height Color-Highlighted Writing Canvas ---
        editor = CaretEditText(this).apply {
            setBackgroundColor(cardColor)
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            hint = "Write or review text here\u2026"
            textSize = 17.5f
            setLineSpacing(dp(4).toFloat(), 1.2f)
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(14), dp(12), dp(14), dp(24))
            minHeight = dp(240)
            inputType = inputType or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            onSelectionMoved = { selStart, _ ->
                updateInspectorForCaret(selStart)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (suppressTextWatcher) return
                    updateStatsBadge()
                    scheduleAnalysis(delayMs = 220L)
                    if (prefsStore.writingArchiveEnabled) {
                        scheduleAutoArchive()
                    }
                }
            })
        }
        editorScroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(cardColor)
            addView(editor, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        root.addView(editorScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // --- Interactive Issue Inspector Dock (sits right above the keyboard) ---
        inspectorBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgBar)
            setPadding(dp(6), dp(5), dp(6), dp(5))
            visibility = View.GONE
        }
        val (prevIss, _) = makePill("\u25c0", specialColor, textPrimary, bold = true, stroke = borderColor) {
            jumpIssue(-1)
        }
        val (nextIss, _) = makePill("\u25b6", specialColor, textPrimary, bold = true, stroke = borderColor) {
            jumpIssue(+1)
        }
        inspectorBar.addView(prevIss, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(3) })
        inspectorBar.addView(nextIss, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(6) })

        inspectorLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        inspectorBar.addView(inspectorLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        })

        inspectorChipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val inspScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(inspectorChipsRow)
        }
        inspectorBar.addView(inspScroll, LinearLayout.LayoutParams(0, dp(34), 1f))
        root.addView(inspectorBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // --- Inline Writing Archive Browser (hidden unless Archive tab is toggled) ---
        archiveContainer = buildArchiveView()
        archiveContainer.visibility = View.GONE
        root.addView(archiveContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        updateLegendText()
        return root
    }

    private fun buildArchiveView(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgPage)
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }

        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val (saveBtn, _) = makePill("Save Draft", accentColor, textOnAccent, bold = true, stroke = null) {
            saveDraftNow(showToast = true)
        }
        val (newBtn, _) = makePill("New Draft", cardColor, textPrimary, bold = false, stroke = borderColor) {
            replaceDraft("", 0, draftId = null)
            toggleArchiveView(false)
        }
        val (exportBtn, _) = makePill("Export .md", specialColor, textPrimary, bold = true, stroke = borderColor) {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
            exportMarkdownLauncher.launch("mcphee-writing-archive-$stamp.md")
        }
        controlsRow.addView(saveBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        controlsRow.addView(newBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        controlsRow.addView(exportBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)))
        box.addView(controlsRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })

        archiveStatusText = TextView(this).apply {
            textSize = 12f
            setTextColor(textSecondary)
        }
        box.addView(archiveStatusText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })

        archiveSearchInput = EditText(this).apply {
            hint = "Search archived writing\u2026"
            textSize = 14f
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(cardColor)
                setStroke(dp(1).coerceAtLeast(1), borderColor)
                cornerRadius = dp(7).toFloat()
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    reloadArchiveList(s?.toString().orEmpty())
                }
            })
        }
        box.addView(archiveSearchInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        archiveListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val listScroll = ScrollView(this).apply {
            addView(archiveListContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        box.addView(listScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return box
    }

    private fun toggleArchiveView(show: Boolean) {
        showingArchive = show
        editorScroll.visibility = if (show) View.GONE else View.VISIBLE
        legendRow.visibility = if (show) View.GONE else View.VISIBLE
        if (show) {
            inspectorBar.visibility = View.GONE
            archiveContainer.visibility = View.VISIBLE
            archiveTabBg.setColor(accentColor)
            archiveTabBg.setStroke(0, 0)
            archiveTabBtn.setTextColor(textOnAccent)
            reloadArchiveList(archiveSearchInput.text?.toString().orEmpty())
        } else {
            archiveContainer.visibility = View.GONE
            archiveTabBg.setColor(cardColor)
            archiveTabBg.setStroke(dp(1).coerceAtLeast(1), borderColor)
            archiveTabBtn.setTextColor(textPrimary)
            updateInspectorForCaret(editor.selectionStart)
        }
    }

    private fun reloadArchiveList(query: String) {
        scope.launch {
            val (entries, saved) = withContext(Dispatchers.IO) {
                archiveStore.listEntries(query = query) to archiveStore.countEntries()
            }
            archiveStatusText.text = WritingArchiveHelper.statusText(prefsStore.writingArchiveEnabled, saved, entries.size)
            archiveListContainer.removeAllViews()
            if (entries.isEmpty()) {
                val empty = TextView(this@WritingComposerActivity).apply {
                    text = if (query.isBlank()) {
                        "No archived writing yet. Turn on Archive or tap Save Draft."
                    } else {
                        "No entries matching \"$query\"."
                    }
                    textSize = 13.5f
                    setTextColor(textSecondary)
                    setPadding(dp(8), dp(14), dp(8), dp(14))
                }
                archiveListContainer.addView(empty)
                return@launch
            }
            val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.US)
            for (entry in entries) {
                archiveListContainer.addView(buildArchiveCard(entry, fmt))
            }
        }
    }

    private fun buildArchiveCard(entry: WritingArchiveEntry, fmt: SimpleDateFormat): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(cardColor)
                setStroke(dp(1).coerceAtLeast(1), if (entry.isPinned) accentColor else borderColor)
                cornerRadius = dp(8).toFloat()
            }
        }
        val title = TextView(this).apply {
            text = (if (entry.isPinned) "\u2605 " else "") + entry.title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val appTag = entry.appPackage?.substringAfterLast('.')?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        val meta = TextView(this).apply {
            text = "${fmt.format(Date(entry.updatedAtMs))} · ${entry.source}$appTag · ${entry.wordCount}w"
            textSize = 11.5f
            setTextColor(textSecondary)
        }
        val preview = TextView(this).apply {
            text = entry.body.replace('\n', ' ').take(140)
            textSize = 12.5f
            setTextColor(textPrimary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val (openBtn, _) = makePill("Open", accentColor, textOnAccent, bold = true, stroke = null) {
            replaceDraft(entry.body, entry.body.length, draftId = entry.id)
            toggleArchiveView(false)
        }
        val (pinBtn, _) = makePill(if (entry.isPinned) "Unpin" else "Pin", specialColor, textPrimary, bold = false, stroke = borderColor) {
            scope.launch {
                withContext(Dispatchers.IO) { archiveStore.togglePinned(entry.id) }
                reloadArchiveList(archiveSearchInput.text?.toString().orEmpty())
            }
        }
        val (shareBtn, _) = makePill("Share", specialColor, textPrimary, bold = false, stroke = borderColor) {
            shareText(entry.body)
        }
        val (delBtn, _) = makePill("Del", specialColor, errColor, bold = false, stroke = borderColor) {
            scope.launch {
                withContext(Dispatchers.IO) { archiveStore.deleteEntry(entry.id) }
                draft.deleted(entry.id)
                reloadArchiveList(archiveSearchInput.text?.toString().orEmpty())
                refreshArchiveBadgeAsync()
            }
        }
        actions.addView(openBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })
        actions.addView(pinBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })
        actions.addView(shareBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })
        actions.addView(delBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)))

        card.addView(title)
        card.addView(meta, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        card.addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        card.addView(actions, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        card.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        }
        return card
    }

    private fun scheduleAnalysis(delayMs: Long) {
        analyzeJob?.cancel()
        val text = editor.text?.toString().orEmpty()
        analyzeJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            val engine = McPheeRuntimeHolder.engineOrNull() ?: return@launch
            try {
                val analysis = engine.analyze(text, profile = activeProfile, includeFixes = true, includeCaps = true)
                val origins = if (highlightMode == WritingHighlightMode.ORIGINS) {
                    engine.originReport(text, profile = activeProfile)
                } else {
                    null
                }
                if (editor.text?.toString() != text) return@launch
                findings = WriterFindings(text, analysis, origins)
                applyHighlightsToEditor()
                updateStatsBadge()
                updateLegendText()
                updateInspectorForCaret(editor.selectionStart)
            } catch (err: Throwable) {
                Log.w(TAG, "WRITER_ANALYZE_FAILED err=${err.javaClass.simpleName}")
            }
        }
    }

    private fun applyHighlightsToEditor() {
        val editable = editor.text ?: return
        val existingBg = editable.getSpans(0, editable.length, WriterBgSpan::class.java)
        for (sp in existingBg) editable.removeSpan(sp)
        val existingUl = editable.getSpans(0, editable.length, WriterUlSpan::class.java)
        for (sp in existingUl) editable.removeSpan(sp)

        val spans = WritingSpanHighlighter.buildSpans(
            textLength = editable.length,
            mode = highlightMode,
            analysis = findings?.analysisOf(editable),
            originReport = findings?.originsOf(editable),
        )
        for (sp in spans) {
            if (sp.start < 0 || sp.end > editable.length || sp.end <= sp.start) continue
            editable.setSpan(WriterBgSpan(colorForTone(sp.tone)), sp.start, sp.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (sp.underline) {
                editable.setSpan(WriterUlSpan(), sp.start, sp.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun colorForTone(tone: HighlightTone): Int = when (tone) {
        HighlightTone.SPELLING -> hlSpelling
        HighlightTone.UNKNOWN -> hlUnknown
        HighlightTone.GRAMMAR -> hlGrammar
        HighlightTone.REPEAT -> hlRepeat
        HighlightTone.SPACING -> hlSpacing
        HighlightTone.ORIGIN_GERMANIC -> hlGermanic
        HighlightTone.ORIGIN_ROMANCE -> hlRomance
        HighlightTone.ORIGIN_GREEK -> hlGreek
        HighlightTone.ORIGIN_OTHER -> hlOther
    }

    private fun updateInspectorForCaret(caret: Int) {
        if (showingArchive) {
            inspectorBar.visibility = View.GONE
            return
        }
        val snapshotText = editor.text.toString()
        // After an edit the bar stays as it is until the new analysis.
        val analysis = findings?.analysisOf(snapshotText) ?: return
        val issues = analysis.issues
        if (issues.isEmpty()) {
            inspectorBar.visibility = View.GONE
            return
        }
        val focused = WritingSpanHighlighter.issueAtCaret(analysis, caret) ?: issues.first()
        inspectorBar.visibility = View.VISIBLE
        inspectorLabel.text = "${focused.category.name.lowercase(Locale.US)}: ${focused.value.take(14)}"
        inspectorChipsRow.removeAllViews()

        val fixes = buildList {
            focused.bestFix?.let { add(it) }
            for (s in focused.suggestions) {
                if (none { it.to == s.to }) add(s)
            }
        }.take(4)

        for (fix in fixes) {
            val expectedOrig = if (fix.start in 0..snapshotText.length && fix.end in fix.start..snapshotText.length) {
                snapshotText.substring(fix.start, fix.end)
            } else {
                ""
            }
            val (btn, _) = makePill(fix.to, accentColor, textOnAccent, bold = true, stroke = null) {
                applySingleFix(fix.start, fix.end, fix.to, snapshotText, expectedOrig)
            }
            inspectorChipsRow.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply {
                marginEnd = dp(4)
            })
        }

        if (focused.value.isNotBlank() && focused.value.all { it.isLetter() || it == '\'' }) {
            // On a board whose keys carry several letters, a word of tap letters alone may be no word at all.
            val lettersFollow = prefsStore.lettersFollow(KeyboardLayout.computeKeyGeometry(prefsStore.qwertyDesign).hasMergedKeys)
            val undecided = SwipeEngineHolder.suggesterOrNull()?.isUndecidedWord(focused.value, presses = emptyList(), lettersFollow) == true
            val (dictBtn, _) = makePill("+ Dict", cardColor, textPrimary, bold = false, stroke = borderColor) {
                val word = focused.value
                scope.launch {
                    withContext(Dispatchers.IO) {
                        PersonalKnowledgeStore.getInstance(this@WritingComposerActivity).addCustomWord(word)
                    }
                    scheduleAnalysis(delayMs = 0L)
                }
            }
            val (ignBtn, _) = makePill("Ignore", cardColor, textSecondary, bold = false, stroke = borderColor) {
                val word = focused.value
                scope.launch {
                    withContext(Dispatchers.IO) {
                        PersonalKnowledgeStore.getInstance(this@WritingComposerActivity).ignoreWord(word)
                    }
                    scheduleAnalysis(delayMs = 0L)
                }
            }
            if (!undecided) {
                inspectorChipsRow.addView(dictBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })
            }
            inspectorChipsRow.addView(ignBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)))
        }
    }

    private fun applySingleFix(
        start: Int,
        end: Int,
        replacement: String,
        expectedText: String,
        expectedOriginal: String,
    ) {
        val editable = editor.text ?: return
        val liveText = editable.toString()
        if (liveText != expectedText) {
            scheduleAnalysis(delayMs = 0L)
            return
        }
        if (start < 0 || end > editable.length || start > end) return
        if (liveText.substring(start, end) != expectedOriginal) {
            scheduleAnalysis(delayMs = 0L)
            return
        }
        recordUndo(liveText)
        editable.replace(start, end, replacement)
        editor.setSelection((start + replacement.length).coerceIn(0, editable.length))
        scheduleAnalysis(delayMs = 0L)
    }

    private fun jumpIssue(delta: Int) {
        scope.launch {
            // Right after an edit the positions are still being found.
            analyzeJob?.join()
            val analysis = findings?.analysisOf(editor.text)
            val target = WritingSpanHighlighter.stepIssue(analysis, editor.selectionStart, delta) ?: return@launch
            val len = editor.text.length
            val s = target.start.coerceIn(0, len)
            val e = target.end.coerceIn(s, len)
            editor.requestFocus()
            editor.setSelection(s, e)
            updateInspectorForCaret(s)
        }
    }

    private fun runFixAll() {
        val text = editor.text?.toString().orEmpty()
        if (text.isBlank()) return
        scope.launch {
            val engine = McPheeRuntimeHolder.engineOrNull() ?: return@launch
            val plan = engine.planLocalFix(text, profile = activeProfile)
            if (editor.text?.toString() != text) {
                scheduleAnalysis(delayMs = 0L)
                return@launch
            }
            if (plan.text == text) {
                val msg = if (plan.grammarFailure != null) {
                    "No automatic fixes pending (grammar check incomplete)"
                } else {
                    "No automatic fixes pending"
                }
                Toast.makeText(this@WritingComposerActivity, msg, Toast.LENGTH_SHORT).show()
                return@launch
            }
            recordUndo(text)
            suppressTextWatcher = true
            editor.setText(plan.text)
            editor.setSelection(plan.text.length)
            suppressTextWatcher = false
            scheduleAnalysis(delayMs = 0L)
            val msg = if (plan.grammarFailure != null) {
                "Applied ${plan.wordChangeCount} fix(es) (grammar check incomplete)"
            } else {
                "Applied ${plan.wordChangeCount} fix(es)"
            }
            Toast.makeText(this@WritingComposerActivity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun runSpaceClean() {
        val text = editor.text?.toString().orEmpty()
        val cleaned = SpaceCleaner.clean(text)
        if (cleaned.changeCount <= 0 || cleaned.text == text) {
            Toast.makeText(this, "Spacing is already clean", Toast.LENGTH_SHORT).show()
            return
        }
        recordUndo(text)
        suppressTextWatcher = true
        editor.setText(cleaned.text)
        editor.setSelection(cleaned.text.length)
        suppressTextWatcher = false
        scheduleAnalysis(delayMs = 0L)
        Toast.makeText(this, "Cleaned ${cleaned.changeCount} spacing issue(s)", Toast.LENGTH_SHORT).show()
    }

    /** Runs a waiting automatic save while its draft's session is still the current one. */
    private fun flushWaitingArchiveSave() {
        val saveWaiting = autoArchiveJob?.isActive == true
        autoArchiveJob?.cancel()
        autoArchiveJob = null
        if (saveWaiting) saveDraftNow(showToast = false, requireAutoEnabled = true)
    }

    private fun recordUndo(before: String) {
        draft.recordUndo(before)
        undoBtn.visibility = View.VISIBLE
    }

    private fun performUndo() {
        // A waiting save of another draft runs in that draft's session; the restored text is saved next.
        if (draft.undoIsOtherDraft) flushWaitingArchiveSave()
        val prev = draft.undo() ?: return
        undoBtn.visibility = View.GONE
        suppressTextWatcher = true
        editor.setText(prev)
        editor.setSelection(prev.length)
        suppressTextWatcher = false
        scheduleAnalysis(delayMs = 0L)
        scheduleAutoArchive()
    }

    private fun sendBackToHostApp() {
        val ctx = launchCtx ?: run {
            finishAndRemoveTask()
            return
        }
        val edited = editor.text?.toString().orEmpty()
        if (prefsStore.writingArchiveEnabled && edited.isNotBlank()) {
            saveDraftNow(showToast = false)
        }
        WriterHandoff.setPendingReturn(
            WriterHandoff.PendingReturn(
                hostPackage = ctx.hostPackage,
                hostFieldId = ctx.hostFieldId,
                originalText = ctx.originalText,
                editedText = edited,
                draftEntry = draft.entry,
            ),
        )
        finishAndRemoveTask()
    }

    private fun openHandwritingStudio() {
        val text = editor.text?.toString().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, "Write something first before rendering a PNG", Toast.LENGTH_SHORT).show()
            return
        }
        if (prefsStore.writingArchiveEnabled) saveDraftNow(showToast = false)
        val ctx = launchCtx
        HandwritingHandoff.setLaunchContext(
            HandwritingHandoff.LaunchContext(
                hostPackage = ctx?.hostPackage,
                hostFieldId = ctx?.hostFieldId ?: 0,
                text = text,
                initialMode = HandwritingHandoff.InitialMode.LOCAL,
            ),
        )
        startActivity(Intent(this, HandwritingOutputActivity::class.java))
        if (ctx != null) {
            // Closing Writer lets Send PNG inside the Studio return straight to the original host app.
            finish()
        }
    }

    private fun copyCurrentText() {
        val text = editor.text?.toString().orEmpty()
        if (text.isEmpty()) return
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("McPhee Writer", text))
        if (prefsStore.writingArchiveEnabled) saveDraftNow(showToast = false)
        Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun shareCurrentText() {
        val text = editor.text?.toString().orEmpty()
        if (text.isBlank()) return
        if (prefsStore.writingArchiveEnabled) saveDraftNow(showToast = false)
        shareText(text)
    }

    private fun shareText(text: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(sendIntent, "Send writing to"))
    }

    private fun scheduleAutoArchive() {
        autoArchiveJob?.cancel()
        if (!prefsStore.writingArchiveEnabled) return
        autoArchiveJob = scope.launch {
            delay(1_800L)
            if (!prefsStore.writingArchiveEnabled) return@launch
            saveDraftNow(showToast = false, requireAutoEnabled = true)
        }
    }

    private fun saveDraftNow(showToast: Boolean, requireAutoEnabled: Boolean = false) {
        if (requireAutoEnabled && !prefsStore.writingArchiveEnabled) return
        val text = editor.text?.toString().orEmpty().trim()
        if (text.isEmpty()) return
        val capturedPkg = launchCtx?.hostPackage
        val prefs = prefsStore
        val store = archiveStore
        val entry = draft.entry
        // Queued outside the activity, so closing Writer neither cancels it nor hides that it failed.
        val app = applicationContext
        val tell = { problem: String ->
            app.mainExecutor.execute { Toast.makeText(app, "Draft not saved: $problem", Toast.LENGTH_LONG).show() }
        }
        val saved = WriterArchiveQueue.process.save(entry, tell) { existingId ->
            if (requireAutoEnabled && !prefs.writingArchiveEnabled) {
                null
            } else {
                store.saveOrUpdateDraft(
                    existingId = existingId,
                    draftKey = entry.key,
                    body = text,
                    source = "writer",
                    appPackage = capturedPkg,
                )
            }
        }
        scope.launch {
            saved.await() ?: return@launch
            refreshArchiveBadgeAsync()
            if (showingArchive) reloadArchiveList(archiveSearchInput.text?.toString().orEmpty())
            if (showToast) Toast.makeText(this@WritingComposerActivity, "Saved to Writing Archive", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshArchiveBadgeAsync() {
        scope.launch {
            val count = withContext(Dispatchers.IO) { archiveStore.countEntries() }
            archiveTabBtn.text = if (count > 0L) "Archive ($count)" else "Archive"
        }
    }

    private fun updateStatsBadge() {
        val text = editor.text?.toString().orEmpty()
        val words = WritingArchiveHelper.countWords(text)
        val issueCount = findings?.issueCount ?: 0
        statsBadge.text = when {
            issueCount > 0 -> "${words}w · $issueCount issue${if (issueCount == 1) "" else "s"}"
            findings?.grammarFailureNote != null -> "${words}w · partly checked"
            else -> "${words}w · clean"
        }
    }

    private fun updateModePills() {
        modeBtns.forEach { (mode, pair) ->
            val active = mode == highlightMode
            pair.second.setColor(if (active) accentColor else cardColor)
            pair.second.setStroke(if (active) 0 else dp(1).coerceAtLeast(1), if (active) 0 else borderColor)
            pair.first.setTextColor(if (active) textOnAccent else textPrimary)
            pair.first.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    private fun updateArchiveTogglePill() {
        val on = prefsStore.writingArchiveEnabled
        autoArchiveToggleBtn.text = if (on) "Archive: ON" else "Archive: OFF"
        autoArchiveToggleBg.setColor(if (on) okColor else cardColor)
        autoArchiveToggleBg.setStroke(if (on) 0 else dp(1).coerceAtLeast(1), if (on) 0 else borderColor)
        autoArchiveToggleBtn.setTextColor(if (on) textOnAccent else textSecondary)
        autoArchiveToggleBtn.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun updateLegendText() {
        legendRow.text = when (highlightMode) {
            WritingHighlightMode.ISSUES -> findings?.grammarFailureNote
                ?: "Colors: Red spelling · Amber grammar · Purple repeat · Teal space/caps · Blue unknown"
            WritingHighlightMode.ORIGINS -> {
                val germ = findings?.originsOf(editor.text)?.germanicPercent?.let { " ($it% Germanic)" }.orEmpty()
                "Origins$germ: Gold Germanic · Blue Romance/Latin · Green Greek · Purple other"
            }
            WritingHighlightMode.CLEAN -> "Clean review canvas (highlights off)"
        }
    }

    private fun makePill(
        label: String,
        bgColor: Int,
        fgColor: Int,
        bold: Boolean,
        stroke: Int?,
        onClick: () -> Unit,
    ): Pair<TextView, GradientDrawable> {
        val bg = GradientDrawable().apply {
            setColor(bgColor)
            if (stroke != null) setStroke(dp(1).coerceAtLeast(1), stroke)
            cornerRadius = dp(7).toFloat()
        }
        val tv = TextView(this).apply {
            text = label
            textSize = 12.5f
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(fgColor)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(9), 0, dp(9), 0)
            background = bg
            setOnClickListener { onClick() }
        }
        return tv to bg
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    companion object {
        private const val TAG = "WritingComposer"
        private const val STATE_EDITOR_TEXT = "writer_editor_text"
        private const val STATE_SEL_END = "writer_sel_end"
        private const val STATE_DRAFT_ID = "writer_draft_id"
        private const val STATE_DRAFT_KEY = "writer_draft_key"
        private const val STATE_PROFILE = "writer_profile"
        private const val STATE_HIGHLIGHT_MODE = "writer_highlight_mode"
        private const val STATE_SHOWING_ARCHIVE = "writer_showing_archive"
        private const val STATE_UNDO_TEXT = "writer_undo_text"
        private const val STATE_UNDO_DRAFT_ID = "writer_undo_draft_id"
        private const val STATE_UNDO_DRAFT_KEY = "writer_undo_draft_key"
        private const val STATE_UNDO_OTHER_DRAFT = "writer_undo_other_draft"
        private const val STATE_HAS_HOST = "writer_has_host"
        private const val STATE_HOST_PACKAGE = "writer_host_pkg"
        private const val STATE_HOST_FIELD_ID = "writer_host_field_id"
        private const val STATE_ORIGINAL_TEXT = "writer_orig_text"
        private const val STATE_CARET_START = "writer_caret_start"
        private const val STATE_CARET_END = "writer_caret_end"
    }
}
