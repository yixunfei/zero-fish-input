package dev.zeroinput.ime.dictionaries

import android.content.Intent
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.ime.AppGraph
import dev.zeroinput.ime.R
import dev.zeroinput.languagepack.BuiltInDictionary
import dev.zeroinput.languagepack.InstalledPublicDictionary
import dev.zeroinput.userdata.DictionaryEditRepository
import dev.zeroinput.userdata.DictionaryEdits

internal class DictionaryManagementRows(
    private val activity: AppCompatActivity,
    private val graph: AppGraph,
    private val command: (String, () -> Unit) -> Unit,
    private val run: ((() -> Boolean) -> Unit, () -> Unit) -> Unit,
    private val refresh: () -> Unit,
    private val download: (String?, InstalledPublicDictionary?) -> Unit,
    private val restoreOriginal: (String, String?, DictionaryEditRepository.Displayed) -> Unit,
) {
    private var dialog: AlertDialog? = null
    private var renameField: EditText? = null
    val renaming get() = renameField != null && dialog?.isShowing == true

    fun builtIn(item: BuiltInDictionary, displayed: DictionaryEditRepository.Displayed) {
        val title = displayed.name ?: builtInTitle(item.table)
        val state = activity.getString(when {
            item.required -> R.string.dictionary_required
            item.deleted -> R.string.dictionary_deleted
            item.enabled -> R.string.dictionary_enabled
            else -> R.string.dictionary_disabled
        })
        command(activity.getString(R.string.dictionary_row, title, state)) {
            if (item.deleted) {
                dialog = MaterialAlertDialogBuilder(activity).setTitle(title)
                    .setMessage(R.string.dictionary_offline_restore_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.dictionary_offline_restore) { _, _ ->
                        operation { graph.builtInDictionaries.restore(item.table) }
                    }.show().secure()
            } else actions(item.id, title, item, null, displayed)
        }
    }

    fun downloaded(item: InstalledPublicDictionary, displayed: DictionaryEditRepository.Displayed) {
        val title = displayed.name ?: item.title
        val state = activity.getString(if (item.enabled) R.string.dictionary_enabled else R.string.dictionary_disabled)
        command(activity.getString(R.string.dictionary_row, title, state)) {
            actions(item.id, title, null, item, displayed)
        }
    }

    private fun actions(
        id: String, title: String, builtin: BuiltInDictionary?, remote: InstalledPublicDictionary?,
        displayed: DictionaryEditRepository.Displayed,
    ) {
        val form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        if (builtin != null) form.addView(android.widget.TextView(activity).apply {
            text = activity.getString(R.string.dictionary_builtin_details,
                activity.getString(R.string.public_dictionary_wanxiang), builtin.version,
                (builtin.replacement?.bytes ?: builtin.bytes) / 1024)
        })
        if (remote != null) form.addView(android.widget.TextView(activity).apply {
            text = activity.getString(R.string.public_dictionary_item, title, dictionarySourceLabel(activity, remote.source), remote.entries,
                remote.bytes / 1024, remote.version.take(12))
        })
        form.addView(MaterialSwitch(activity).apply {
            setText(R.string.public_dictionary_enable)
            isChecked = builtin?.enabled ?: requireNotNull(remote).enabled
            isEnabled = builtin?.required != true && builtin?.deleted != true
            setOnCheckedChangeListener { _, enabled -> operation {
                if (builtin != null) graph.builtInDictionaries.setEnabled(builtin.table, enabled)
                else graph.publicDictionaries.setEnabled(id, enabled)
            } }
        })
        fun action(label: Int, work: () -> Unit) { form.addView(MaterialButton(activity).apply { setText(label); setOnClickListener { close(); work() } }) }
        action(R.string.dictionary_entries) {
            activity.startActivity(Intent(activity, DictionaryEntryActivity::class.java).putExtra(DictionaryEntryActivity.EXTRA_ID, id))
        }
        action(R.string.dictionary_rename) { rename(id, title, displayed.name, displayed.generation) }
        action(R.string.dictionary_redownload) { download(builtin?.table, remote) }
        if (builtin != null) action(R.string.dictionary_offline_restore) {
            confirm(R.string.dictionary_offline_restore_confirm) { operation { graph.builtInDictionaries.restore(builtin.table) } }
        }
        action(R.string.dictionary_restore_original) {
            confirm(R.string.dictionary_restore_original_confirm) { restoreOriginal(id, builtin?.table, displayed) }
        }
        if (builtin?.required != true) action(R.string.public_dictionary_remove) {
            confirm(R.string.dictionary_remove_notice) { operation {
                if (builtin != null) graph.builtInDictionaries.remove(builtin.table) else graph.publicDictionaries.remove(id)
            } }
        }
        dialog = MaterialAlertDialogBuilder(activity).setTitle(title)
            .setView(android.widget.ScrollView(activity).apply { addView(form) })
            .setNegativeButton(android.R.string.cancel, null).show().secure()
    }

    private fun rename(id: String, title: String, localName: String?, generation: Long) {
        val fields = DictionaryEditorFields(activity)
        val field = fields.field(R.string.dictionary_name, DictionaryEdits.MAX_NAME_LENGTH, title)
        val shown = MaterialAlertDialogBuilder(activity).setTitle(R.string.dictionary_rename).setView(field)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.save, null).create().secure()
        shown.setOnDismissListener {
            field.text.clear()
            if (dialog === shown) { dialog = null; renameField = null }
        }
        shown.setOnShowListener {
            shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (dialog !== shown || !shown.isShowing || !field.isEnabled || !fields.canSubmit()) return@setOnClickListener
                val name = field.text.toString().trim()
                if (!DictionaryEdits.isValidName(name)) {
                    field.requestFocus()
                    field.error = activity.getString(if (name.isBlank()) R.string.dictionary_name_required
                        else R.string.dictionary_name_invalid)
                    return@setOnClickListener
                }
                run({ current -> graph.dictionaryEdits.rename(id, name, generation, localName, current) }) {
                    if (dialog === shown) {
                        close()
                        refresh()
                    }
                }
            }
        }
        dialog = shown
        renameField = field
        shown.show()
    }

    fun setRenameSaving(saving: Boolean) {
        val field = renameField ?: return
        val shown = dialog?.takeIf { it.isShowing } ?: return
        field.isEnabled = !saving
        shown.setCancelable(!saving)
        shown.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = !saving
        shown.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = !saving
    }

    fun renameFailed(conflict: Boolean) {
        val field = renameField?.takeIf { renaming } ?: return
        field.requestFocus()
        field.error = activity.getString(if (conflict) R.string.dictionary_name_changed
            else R.string.dictionary_name_not_saved)
    }

    private fun confirm(message: Int, action: () -> Unit) {
        dialog = MaterialAlertDialogBuilder(activity).setMessage(message).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> action() }.show().secure()
    }
    private fun operation(work: (() -> Boolean) -> Unit) {
        run(work, refresh)
    }
    fun close() { dialog?.dismiss(); dialog = null; renameField = null }
    private fun AlertDialog.secure(): AlertDialog = apply { window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    private fun builtInTitle(table: String): String {
        val index = graphTableOrder.indexOf(table)
        return activity.resources.getStringArray(R.array.dictionary_builtin_names).getOrNull(index) ?: table
    }
    private val graphTableOrder = listOf("zi", "jichu", "lianxiang", "cuoyin", "duoyin", "shici", "diming", "yixue",
        "huaxue", "yaopin", "mingren", "yiren", "wuzhong", "renming", "taifeng", "fangyan")
}
