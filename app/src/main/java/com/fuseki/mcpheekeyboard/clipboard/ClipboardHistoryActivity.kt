package com.fuseki.mcpheekeyboard.clipboard

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fuseki.mcpheekeyboard.R
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class ClipboardHistoryActivity : AppCompatActivity() {

    private lateinit var repository: ClipboardRepository
    private lateinit var adapter: ClipsAdapter
    private lateinit var recyclerClips: RecyclerView
    private lateinit var textEmpty: TextView
    private var currentQuery: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_clipboard_history)
        repository = ClipboardRepository.getInstance(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }

        recyclerClips = findViewById(R.id.recyclerClips)
        textEmpty = findViewById(R.id.textEmpty)

        adapter = ClipsAdapter(
            onCopy = { clip ->
                repository.copyToSystemClipboard(clip.content)
                Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            },
            onTogglePin = { clip ->
                lifecycleScope.launch {
                    repository.togglePinned(clip.id)
                    reload()
                }
            },
            onDelete = { clip ->
                lifecycleScope.launch {
                    repository.deleteClip(clip.id)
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
            lifecycleScope.launch {
                repository.clearUnpinned()
                reload()
            }
        }

        reload()
    }

    private fun reload() {
        lifecycleScope.launch {
            val items = if (currentQuery.isBlank()) {
                repository.getAllClips()
            } else {
                repository.searchClips(currentQuery)
            }
            adapter.submit(items)
            textEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            recyclerClips.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private class ClipsAdapter(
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
            holder.textContent.text = item.content
            val pinTag = if (item.isPinned) "PINNED \u00b7 " else ""
            holder.textMeta.text = "$pinTag${item.category.uppercase()} \u00b7 ${timeFormat.format(Date(item.timestamp))}"
            holder.itemView.setOnClickListener { onCopy(item) }
            holder.buttonPin.alpha = if (item.isPinned) 1.0f else 0.45f
            holder.buttonPin.setOnClickListener { onTogglePin(item) }
            holder.buttonDelete.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size

        class ClipViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textContent: TextView = view.findViewById(R.id.textContent)
            val textMeta: TextView = view.findViewById(R.id.textMeta)
            val buttonPin: ImageButton = view.findViewById(R.id.buttonPin)
            val buttonDelete: ImageButton = view.findViewById(R.id.buttonDelete)
        }
    }
}
