package dev.zeroinput.ime.ai.device

import android.content.Context
import android.text.InputFilter
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.R

internal object DeviceAppChoiceDialog {
    private const val PAGE_SIZE = 128

    fun filter(choices: List<DeviceAgentAppChoice>, query: String): List<DeviceAgentAppChoice> {
        val term = query.trim()
        return if (term.isEmpty()) choices else choices.filter {
            it.label.contains(term, true) || it.packageName.contains(term, true)
        }
    }

    fun show(context: Context, choices: List<DeviceAgentAppChoice>, discoveryLimited: Boolean = false,
        selected: (DeviceAgentAppChoice) -> Unit): AlertDialog {
        val input = EditText(context).apply {
            setHint(R.string.ai_target_search); isSingleLine = true; isSaveEnabled = false
            filters = arrayOf(InputFilter.LengthFilter(255))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        var matches = choices
        var visibleCount = 0
        val adapter = ArrayAdapter<String>(context, android.R.layout.simple_list_item_1)
        fun showRows(limit: Int) {
            visibleCount = minOf(limit, matches.size)
            adapter.setNotifyOnChange(false)
            adapter.clear()
            adapter.addAll(matches.take(visibleCount).map { "${it.label}\n${it.packageName}" })
            if (visibleCount < matches.size) adapter.add(context.getString(R.string.ai_device_search_more))
            adapter.notifyDataSetChanged()
        }
        showRows(PAGE_SIZE)
        val list = object : ListView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxHeight = (280 * resources.displayMetrics.density).toInt()
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(
                    minOf(maxHeight, View.MeasureSpec.getSize(heightMeasureSpec)), View.MeasureSpec.AT_MOST))
            }
        }.apply { this.adapter = adapter }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            addView(input)
            if (discoveryLimited) addView(TextView(context).apply { setText(R.string.ai_device_search_limited) })
            addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.ai_device_choose_app)
            .setView(body).setNegativeButton(R.string.cancel, null).create()
        list.setOnItemClickListener { _, _, position, _ ->
            if (position == visibleCount && visibleCount < matches.size) {
                showRows(visibleCount + PAGE_SIZE)
            } else if (position in 0 until visibleCount) {
                selected(matches[position])
                dialog.dismiss()
            }
        }
        input.doAfterTextChanged {
            matches = filter(choices, it?.toString().orEmpty())
            showRows(PAGE_SIZE)
            list.setSelection(0)
        }
        dialog.setOnDismissListener { input.text?.clear() }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        return dialog
    }
}
