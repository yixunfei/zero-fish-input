package dev.zeroinput.ime.textstego

import android.content.Context
import android.text.InputFilter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.R

internal class MappingEditor(private val context: Context) {
    private var dialog: AlertDialog? = null
    fun close() { dialog?.dismiss(); dialog = null }

    fun show(values: List<NamedMapping>, save: (List<NamedMapping>) -> Unit) {
        close()
        val choices = values.map { it.name } + if (values.size < MappingCatalog.MAX_CUSTOM)
            listOf(context.getString(R.string.stego_mapping_add)) else emptyList()
        dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.stego_mapping_manage)
            .setItems(choices.toTypedArray()) { _, index -> edit(values, index, save) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun edit(values: List<NamedMapping>, index: Int, save: (List<NamedMapping>) -> Unit) {
        val original = values.getOrNull(index)
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (24 * resources.displayMetrics.density).toInt()
            setPadding(inset, 0, inset, 0)
        }
        val labels = context.resources.getStringArray(R.array.stego_mapping_fields)
        val fields = labels.mapIndexed { position, label ->
            EditText(context).apply {
                hint = label
                setSingleLine()
                isSaveEnabled = false
                filters = arrayOf(InputFilter.LengthFilter(if (position == 0) 32 else 12))
                setText(if (position == 0) original?.name else original?.symbols?.get(position - 1))
                form.addView(this)
            }
        }
        val builder = MaterialAlertDialogBuilder(context).setTitle(R.string.stego_mapping_manage)
            .setView(ScrollView(context).apply { addView(form) })
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null)
        if (original != null) builder.setNeutralButton(R.string.stego_mapping_delete) { _, _ ->
            dialog = MaterialAlertDialogBuilder(context).setMessage(R.string.stego_mapping_delete_warning)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok) { _, _ ->
                    save(values.filterIndexed { i, _ -> i != index })
                }.show()
        }
        val editor = builder.create()
        dialog = editor
        editor.setOnShowListener { editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = fields.first().text.toString().trim()
            val entry = try {
                require(values.filterIndexed { i, _ -> i != index }.none { it.name == name })
                NamedMapping(name, fields.drop(1).map { it.text.toString() })
            } catch (_: IllegalArgumentException) {
                fields.first().error = context.getString(R.string.stego_mapping_invalid)
                return@setOnClickListener
            }
            val next = values.toMutableList()
            if (original == null) next.add(entry) else next[index] = entry
            save(next)
            editor.dismiss()
        } }
        editor.show()
    }
}
