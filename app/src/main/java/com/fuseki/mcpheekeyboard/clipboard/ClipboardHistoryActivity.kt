package com.fuseki.mcpheekeyboard.clipboard

import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fuseki.mcpheekeyboard.R
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

class ClipboardHistoryActivity : AppCompatActivity() {

    private lateinit var repository: ClipboardRepository
    private lateinit var adapter: ClipsAdapter
    private lateinit var recyclerClips: RecyclerView
    private lateinit var textEmpty: TextView
    private var currentQuery: String = ""
    private var reloadGeneration: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        setContentView(R.layout.activity_clipboard_history)
        repository = ClipboardRepository.getInstance(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }

        recyclerClips = findViewById(R.id.recyclerClips)
        textEmpty = findViewById(R.id.textEmpty)

        adapter = ClipsAdapter(
            scope = lifecycleScope,
            onCopy = { clip ->
                if (clip.isImage) {
                    val uri = repository.getFileProviderUri(clip)
                    if (uri != null) {
                        repository.copyImageToSystemClipboard(uri)
                        Toast.makeText(this, "Image copied to clipboard", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Image file no longer available", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val copied = repository.copyToSystemClipboard(clip.content)
                    val notice = if (copied) "Copied to clipboard" else "Clipboard copy unconfirmed"
                    Toast.makeText(this, notice, Toast.LENGTH_SHORT).show()
                }
            },
            onTogglePin = { clip ->
                lifecycleScope.launch {
                    runCatching { repository.togglePinned(clip.id) }
                        .onFailure { err ->
                            Log.e(TAG, "CLIP_PIN_FAILED err=${err.javaClass.simpleName}")
                            Toast.makeText(this@ClipboardHistoryActivity, "Could not update pin", Toast.LENGTH_SHORT).show()
                        }
                    reload()
                }
            },
            onDelete = { clip ->
                lifecycleScope.launch {
                    runCatching { repository.deleteClip(clip.id) }
                        .onFailure { err ->
                            Log.e(TAG, "CLIP_DELETE_FAILED err=${err.javaClass.simpleName}")
                            Toast.makeText(this@ClipboardHistoryActivity, "Could not delete clip", Toast.LENGTH_SHORT).show()
                        }
                    reload()
                }
            },
        )
        recyclerClips.layoutManager = LinearLayoutManager(this)
        recyclerClips.adapter = adapter

        findViewById<EditText>(R.id.editSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                currentQuery = s?.toString().orEmpty()
                reload()
            }
        })

        findViewById<Button>(R.id.buttonClearUnpinned).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear unpinned clips?")
                .setMessage("Delete all unpinned clipboard history? Pinned clips will be kept.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ ->
                    lifecycleScope.launch {
                        runCatching { repository.clearUnpinned() }
                            .onFailure { err ->
                                Log.e(TAG, "CLIP_CLEAR_FAILED err=${err.javaClass.simpleName}")
                                Toast.makeText(this@ClipboardHistoryActivity, "Could not clear clips", Toast.LENGTH_SHORT).show()
                            }
                        reload()
                    }
                }
                .show()
        }

        reload()
    }

    private fun reload() {
        val gen = ++reloadGeneration
        val query = currentQuery
        lifecycleScope.launch {
            val result = runCatching {
                if (query.isBlank()) {
                    repository.getAllClips()
                } else {
                    repository.searchClips(query)
                }
            }
            if (gen != reloadGeneration) return@launch
            result.onSuccess { items ->
                adapter.submit(items)
                textEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                recyclerClips.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            }.onFailure { err ->
                Log.e(TAG, "CLIP_RELOAD_FAILED err=${err.javaClass.simpleName}")
                Toast.makeText(this@ClipboardHistoryActivity, "Failed to load clipboard history", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private class ClipsAdapter(
        private val scope: CoroutineScope,
        private val onCopy: (ClipItem) -> Unit,
        private val onTogglePin: (ClipItem) -> Unit,
        private val onDelete: (ClipItem) -> Unit,
    ) : RecyclerView.Adapter<ClipsAdapter.ClipViewHolder>() {

        private val items = mutableListOf<ClipItem>()
        private val timeFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)

        fun submit(newItems: List<ClipItem>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ClipViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_clip, parent, false)
            return ClipViewHolder(v)
        }

        override fun onBindViewHolder(holder: ClipViewHolder, position: Int) {
            val item = items[position]
            holder.textContent.text = item.historyText()
            bindPicture(holder, item)
            val pinTag = if (item.isPinned) "PINNED \u00b7 " else ""
            holder.textMeta.text = "$pinTag${item.category.uppercase()} \u00b7 ${timeFormat.format(Date(item.timestamp))}"
            holder.itemView.setOnClickListener { onCopy(item) }
            holder.buttonPin.alpha = if (item.isPinned) 1.0f else 0.45f
            holder.buttonPin.setOnClickListener { onTogglePin(item) }
            holder.buttonDelete.setOnClickListener { onDelete(item) }
        }

        /** The keyboard shares this main thread, so a picture not decoded yet is read on another one. */
        private fun bindPicture(holder: ClipViewHolder, item: ClipItem) {
            holder.pictureJob?.cancel()
            val path = if (item.isImage) item.imagePath else null
            holder.imageClip.visibility = if (path != null) View.VISIBLE else View.GONE
            if (path == null) return
            val sidePx = holder.imageClip.layoutParams.width
            val ready = ClipThumbnailCache.cached(path, sidePx)
            holder.imageClip.setImageBitmap(ready)
            if (ready != null) return
            holder.pictureJob = scope.launch {
                val picture = withContext(Dispatchers.IO) { ClipThumbnailCache.getOrDecode(path, sidePx) }
                holder.imageClip.setImageBitmap(picture)
                if (picture == null) {
                    holder.imageClip.visibility = View.GONE
                    holder.textContent.text = item.missingPictureText(fileExists = File(path).exists())
                }
            }
        }

        override fun getItemCount(): Int = items.size

        class ClipViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val imageClip: ImageView = view.findViewById(R.id.imageClip)
            var pictureJob: Job? = null
            val textContent: TextView = view.findViewById(R.id.textContent)
            val textMeta: TextView = view.findViewById(R.id.textMeta)
            val buttonPin: ImageButton = view.findViewById(R.id.buttonPin)
            val buttonDelete: ImageButton = view.findViewById(R.id.buttonDelete)
        }
    }

    companion object {
        private const val TAG = "ClipboardHistoryActivity"
    }
}
