package com.fuseki.mcpheekeyboard.image

import android.app.AlertDialog
import android.content.Context
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/**
 * Reusable dialogs for browsing, adding, editing, duplicating, deleting, and resetting AI image
 * outer-prompt presets (`{{input}}`) from both Settings and the Handwritten PNG Studio.
 */
object ImagePromptDialogs {

    fun showManagePromptsDialog(
        context: Context,
        currentConfig: ImageGenConfig,
        onConfigUpdated: (ImageGenConfig) -> Unit,
    ) {
        val prompts = currentConfig.effectivePrompts()
        val labels = prompts.map { p ->
            val provTag = p.preferredProvider?.shortLabel?.let { " · $it" }.orEmpty()
            "${p.label} (${p.aspectRatio}$provTag)"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle("AI Image Outer Prompts (${prompts.size})")
            .setItems(labels) { _, which ->
                showEditSinglePromptDialog(
                    context = context,
                    currentConfig = currentConfig,
                    existing = prompts[which],
                    index = which,
                    onConfigUpdated = onConfigUpdated,
                )
            }
            .setPositiveButton("Add Prompt") { _, _ ->
                showEditSinglePromptDialog(
                    context = context,
                    currentConfig = currentConfig,
                    existing = null,
                    index = -1,
                    onConfigUpdated = onConfigUpdated,
                )
            }
            .setNeutralButton("Reset Defaults") { _, _ ->
                val updated = currentConfig.copy(prompts = ImageGenConfig.DEFAULT_PROMPTS)
                onConfigUpdated(updated)
                Toast.makeText(context, "Reset default image outer prompts", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    fun showEditSinglePromptDialog(
        context: Context,
        currentConfig: ImageGenConfig,
        existing: ImagePromptPreset?,
        index: Int,
        onConfigUpdated: (ImageGenConfig) -> Unit,
    ) {
        val density = context.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val smallGap = (8 * density).toInt()

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, smallGap, pad, smallGap)
        }

        val labelTitle = TextView(context).apply { text = "Style Name" }
        val labelEdit = EditText(context).apply {
            hint = "e.g. Fountain Letter, Postcard, Chalkboard"
            setText(existing?.label.orEmpty())
            isSingleLine = true
        }

        val promptTitle = TextView(context).apply {
            text = "Outer Prompt (use {{input}} where your typed text goes)"
            setPadding(0, smallGap, 0, 0)
        }
        val promptEdit = EditText(context).apply {
            hint = "Describe paper, pen, framing, lighting, and exact transcription...\n\n{{input}}"
            setText(
                existing?.promptTemplate
                    ?: "Direct overhead flat photograph of warm cream cotton stationery in soft natural daylight. Written in super clear, neat dark-blue fountain pen handwriting. Transcribe this exact text verbatim without altering any words or punctuation:\n\n{{input}}",
            )
            minLines = 5
            maxLines = 12
        }

        val arTitle = TextView(context).apply {
            text = "Default Aspect Ratio"
            setPadding(0, smallGap, 0, 0)
        }
        val arOptions = ImageGenConfig.SUPPORTED_ASPECT_RATIOS
        val arSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, arOptions)
            val idx = arOptions.indexOf(existing?.aspectRatio ?: currentConfig.aspectRatio).coerceAtLeast(0)
            setSelection(idx)
        }

        val provTitle = TextView(context).apply {
            text = "Preferred Provider (optional)"
            setPadding(0, smallGap, 0, 0)
        }
        val providerChoices: List<ImageProvider?> = listOf(null) + ImageProvider.entries
        val providerLabels = providerChoices.map { it?.displayName ?: "Use active provider" }
        val provSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, providerLabels)
            val idx = providerChoices.indexOf(existing?.preferredProvider).coerceAtLeast(0)
            setSelection(idx)
        }

        container.addView(labelTitle)
        container.addView(labelEdit)
        container.addView(promptTitle)
        container.addView(promptEdit)
        container.addView(arTitle)
        container.addView(arSpinner)
        container.addView(provTitle)
        container.addView(provSpinner)

        val scroll = ScrollView(context).apply { addView(container) }

        val builder = AlertDialog.Builder(context)
            .setTitle(if (existing == null) "New Image Outer Prompt" else "Edit '${existing.label}'")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                val label = labelEdit.text?.toString()?.trim().orEmpty()
                val template = promptEdit.text?.toString()?.trim().orEmpty()
                if (label.isEmpty() || template.isEmpty()) {
                    Toast.makeText(context, "Style name and outer prompt are required", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val chosenAr = arOptions.getOrElse(arSpinner.selectedItemPosition) { "3:4" }
                val chosenProv = providerChoices.getOrNull(provSpinner.selectedItemPosition)
                val nextPreset = ImagePromptPreset(
                    id = existing?.id ?: ("img_prompt_" + System.currentTimeMillis()),
                    label = label,
                    promptTemplate = template,
                    aspectRatio = chosenAr,
                    preferredProvider = chosenProv,
                )
                val nextList = currentConfig.effectivePrompts().toMutableList()
                if (index in nextList.indices) {
                    nextList[index] = nextPreset
                } else {
                    nextList.add(nextPreset)
                }
                onConfigUpdated(currentConfig.copy(prompts = nextList))
            }
            .setNegativeButton("Cancel", null)

        if (existing != null && index >= 0) {
            builder.setNeutralButton("Delete") { _, _ ->
                val nextList = currentConfig.effectivePrompts().toMutableList()
                if (index in nextList.indices) {
                    nextList.removeAt(index)
                }
                onConfigUpdated(
                    currentConfig.copy(prompts = nextList.ifEmpty { ImageGenConfig.DEFAULT_PROMPTS }),
                )
            }
        }
        builder.show()
    }
}
