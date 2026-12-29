package dev.zeroinput.ime.settings

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ai.api.AiModelCatalogEvent
import dev.zeroinput.ime.R
import dev.zeroinput.userdata.AiConfiguration

/** Discovery changes only this protected editor's draft, after explicit model selection. */
internal class AiModelPicker(
    private val context: Context,
    private val models: EditText,
    private val modelNames: () -> List<String>,
    private val configuration: () -> AiConfiguration,
    private val start: (AiConfiguration, (AiModelCatalogEvent) -> Unit) -> AutoCloseable,
    private val secure: (AlertDialog) -> AlertDialog,
    private val validate: () -> Boolean = { true },
) : AutoCloseable {
    private val status = TextView(context).apply { isSaveEnabled = false }
    private val fetch = MaterialButton(context).apply {
        setText(R.string.ai_fetch_models); isAllCaps = false
        setOnClickListener { fetch() }
    }
    private var generation = 0L
    private var request: AutoCloseable? = null
    private var selection: AlertDialog? = null
    private val observer = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { cancel() }
        override fun afterTextChanged(s: Editable?) = Unit
    }
    private var observed = emptyList<EditText>()

    fun attach(fields: LinearLayout, endpoint: EditText, key: EditText) {
        fields.addView(fetch)
        fields.addView(status)
        observed = listOf(endpoint, key, models)
        observed.forEach { it.addTextChangedListener(observer) }
    }

    private fun fetch() {
        cancel()
        if (!validate()) return
        val snapshot = configuration()
        if (!snapshot.enabled || !snapshot.networkAllowed) {
            status.visibility = android.view.View.VISIBLE
            status.setText(R.string.ai_setup_network_required)
            return
        }
        val token = generation
        status.visibility = android.view.View.VISIBLE
        fetch.isEnabled = false
        val active = start(snapshot) { event ->
            if (generation != token) return@start
            fetch.isEnabled = event != AiModelCatalogEvent.Started
            when (event) {
                AiModelCatalogEvent.Started -> status.setText(R.string.ai_models_loading)
                AiModelCatalogEvent.Cancelled -> status.setText(R.string.ai_test_cancelled)
                is AiModelCatalogEvent.Failed -> {
                    status.text = context.getString(R.string.ai_models_failed, aiSettingsError(context, event.error))
                }
                is AiModelCatalogEvent.Completed -> {
                    status.text = context.resources.getQuantityString(R.plurals.ai_models_found, event.models.size, event.models.size)
                    choose(event.models, token)
                }
            }
        }
        if (generation == token) request = active else active.close()
    }

    private fun choose(found: List<String>, token: Long) {
        val previous = modelNames()
        val entries = (previous + found).distinct()
        val selected = previous.toMutableSet()
        val dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.ai_models_select)
            .setMultiChoiceItems(entries.toTypedArray(), entries.map { it in selected }.toBooleanArray()) { _, index, checked ->
                if (checked) selected += entries[index] else selected -= entries[index]
            }.setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ai_models_apply, null).create()
        selection = secure(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (generation != token) { dialog.dismiss(); return@setOnClickListener }
            if (selected.size !in 1..AiModelNames.MAX_MODELS) {
                android.widget.Toast.makeText(context, R.string.ai_models_invalid, android.widget.Toast.LENGTH_SHORT).show()
            } else {
                models.setText(AiModelNames.format(entries.filter { it in selected }))
                dialog.dismiss()
            }
        }
    }

    fun cancel() {
        generation++
        request?.close(); request = null
        selection?.dismiss(); selection = null
        status.text = ""
        status.visibility = android.view.View.GONE
        fetch.isEnabled = true
    }

    override fun close() {
        cancel()
        observed.forEach { it.removeTextChangedListener(observer) }
        observed = emptyList()
    }
}

/** Only the editable representation uses delimiters. Catalog and saved IDs stay intact. */
internal object AiModelNames {
    const val MAX_MODELS = 32
    private const val MAX_ID = 128
    // Each quote can double, plus enclosing quotes and separators between IDs.
    const val MAX_FIELD = MAX_MODELS * (MAX_ID * 2 + 2) + (MAX_MODELS - 1) * 2

    private fun Char.separator() = this == ',' || this == '，' || this == '\n' || this == '\r'

    fun format(names: List<String>): String = names.joinToString(", ") { id ->
        if (id == id.trim() && id.none { it.separator() || it == '"' }) id
        else "\"" + id.replace("\"", "\"\"") + "\""
    }

    /** A partial or ambiguous edit must never select a different transport model. */
    fun parse(text: String): List<String>? {
        if (text.length > MAX_FIELD) return null
        val ids = linkedSetOf<String>()
        var index = 0
        while (index < text.length) {
            if (text[index].separator() || text[index].isWhitespace()) {
                index++
                continue
            }
            val id = if (text[index] == '"') {
                index++
                val quoted = StringBuilder()
                while (true) {
                    if (index >= text.length) return null
                    val char = text[index++]
                    if (char == '"') {
                        if (text.getOrNull(index) != '"') break
                        index++
                    }
                    quoted.append(char)
                }
                while (index < text.length && !text[index].separator() && text[index].isWhitespace()) index++
                if (index < text.length && !text[index].separator()) return null
                quoted.toString()
            } else {
                val start = index
                while (index < text.length && !text[index].separator()) {
                    if (text[index++] == '"') return null
                }
                text.substring(start, index).trimEnd()
            }
            if (id.isBlank() || id.length > MAX_ID || id.any(Char::isISOControl)) return null
            ids += id
            if (ids.size > MAX_MODELS) return null
        }
        return ids.toList()
    }
}
