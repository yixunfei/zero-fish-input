package dev.zeroinput.ime.ui

import android.widget.TextView
import androidx.appcompat.widget.PopupMenu

/** Only saved model identifiers enter the UI; stale menus cannot change a new session. */
internal class AiModelMenu(
    private val anchor: TextView,
    private val select: (String) -> Unit,
    private val settings: () -> Unit,
    private val setLocal: (Boolean) -> Unit,
    private val localSettings: () -> Unit,
) {
    private var models = emptyList<String>()
    private var selected: String? = null
    private var revision = 0L
    private var popup: PopupMenu? = null
    var local = false
        private set

    fun renderMode(value: Boolean) {
        if (value == local) return
        local = value
        update(emptyList(), null)
    }

    fun render(values: List<String>, current: String?) {
        val choices = values.take(32)
        val choice = current?.takeIf { it in choices }
        if (choices != models || choice != selected) update(choices, choice)
    }

    private fun update(choices: List<String>, choice: String?) {
        dismiss()
        models = choices.toList()
        selected = choice
        anchor.text = selected?.let { anchor.context.getString(if (local) R.string.ai_local_model_named else R.string.ai_current_model, it) }
            ?: anchor.context.getString(if (local) R.string.ai_local_choose_model else R.string.ai_switch_model)
        anchor.contentDescription = selected?.let { anchor.context.getString(R.string.ai_switch_named_model, it) }
            ?: anchor.context.getString(R.string.ai_switch_model)
    }

    fun setEnabled(enabled: Boolean) {
        if (enabled == anchor.isEnabled) return
        anchor.isEnabled = enabled
        if (!enabled) dismiss()
    }

    fun show() {
        if (!anchor.isEnabled) return
        dismiss()
        val token = revision
        val entries = models
        popup = PopupMenu(anchor.context, anchor).also { menu ->
            entries.forEachIndexed { index, model ->
                menu.menu.add(0, index, index, model).apply { isCheckable = true; isChecked = model == selected }
            }
            menu.menu.add(1, MODE, 50, if (local) R.string.ai_remote_mode else R.string.ai_local_mode)
            menu.menu.add(1, MANAGE, 51, R.string.ai_local_manage_models)
            if (!local && entries.isEmpty()) menu.menu.add(1, SETTINGS, 52, R.string.ai_switch_model)
            menu.setOnMenuItemClickListener {
                if (token == revision && anchor.isEnabled) when (it.itemId) {
                    MODE -> setLocal(!local)
                    MANAGE -> localSettings()
                    SETTINGS -> settings()
                    else -> entries.getOrNull(it.itemId)?.takeUnless { model -> model == selected }?.let(select)
                }
                true
            }
            menu.show()
        }
    }

    fun dismiss() { revision++; popup?.dismiss(); popup = null }

    private companion object {
        const val MODE = 100
        const val MANAGE = 101
        const val SETTINGS = 102
    }
}
