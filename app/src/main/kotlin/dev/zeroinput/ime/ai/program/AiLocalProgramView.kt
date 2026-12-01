package dev.zeroinput.ime.ai.program

import android.content.Context
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.os.Build
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputLayout
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ai.LocalWorkbenchField
import dev.zeroinput.program.LocalProgram
import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.LocalProgram.Outcome

internal class AiLocalProgramView(context: Context) : ScrollView(context) {
    private val source = editor(R.id.ai_local_source, LocalProgram.MAX_SOURCE_BYTES)
    private val parameters = editor(R.id.ai_local_parameters, LocalProgram.MAX_DATA_BYTES)
    private val titleBar = MaterialToolbar(context).apply {
        setTitle(dev.zeroinput.ime.ui.R.string.ai_local_program)
        setNavigationIcon(R.drawable.ic_arrow_back)
        setNavigationContentDescription(R.string.navigate_up)
    }
    private val example = button(R.id.ai_local_example, R.string.ai_local_example)
    private val validate = button(R.id.ai_local_validate, R.string.ai_local_validate)
    private val run = button(R.id.ai_local_run, R.string.ai_local_run)
    private val stop = button(R.id.ai_local_stop, R.string.ai_local_stop)
    private val status = TextView(context).apply {
        id = R.id.ai_local_status
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val result = TextView(context).apply {
        id = R.id.ai_local_result
        typeface = Typeface.MONOSPACE
        if (Build.VERSION.SDK_INT >= 29) breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        setTextIsSelectable(false)
        visibility = GONE
    }
    private var available = false
    private var message: CharSequence? = null

    init {
        isFillViewport = true
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            addView(titleBar)
            setPadding(dp(16), 0, dp(16), dp(16))
            addView(example)
            addView(field(source, R.string.ai_local_source))
            addView(field(parameters, R.string.ai_local_parameters))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                listOf(validate, run, stop).forEach { addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
            })
            addView(status)
            addView(result)
            requestFocus()
        })
        controls(enabled = false, busy = false)
    }

    fun bind(
        onBack: () -> Unit,
        onExample: () -> Unit,
        onSubmit: (LocalProgram.Mode) -> Unit,
        onStop: () -> Unit,
        onEdit: () -> Unit,
    ) {
        titleBar.setNavigationOnClickListener { onBack() }
        example.setOnClickListener { onExample() }
        validate.setOnClickListener { onSubmit(LocalProgram.Mode.VALIDATE) }
        run.setOnClickListener { onSubmit(LocalProgram.Mode.RUN) }
        stop.setOnClickListener { onStop() }
        for (field in listOf(source, parameters)) {
            field.doAfterTextChanged { onEdit() }
            field.onLimit = {
                onEdit()
                show(R.string.ai_local_input_size)
            }
        }
    }

    fun inputs(): Pair<String, String> = source.text.toString() to parameters.text.toString()

    fun example() {
        source.setText(AiLocalProgramExample.source)
        parameters.setText(AiLocalProgramExample.parameters)
    }

    fun clearInputs() {
        source.setText("")
        parameters.setText("")
    }

    fun controls(enabled: Boolean, busy: Boolean) {
        available = enabled
        source.isEnabled = enabled
        parameters.isEnabled = enabled
        example.isEnabled = enabled && !busy
        validate.isEnabled = enabled && !busy
        run.isEnabled = enabled && !busy
        stop.isEnabled = enabled && busy
        renderStatus()
    }

    fun show(res: Int?) = render(res?.let(context::getText))

    fun show(outcome: Outcome) {
        when (outcome) {
            Outcome.Validated -> show(R.string.ai_local_valid)
            is Outcome.Result -> render(context.getText(R.string.ai_local_result), outcome.json)
            is Outcome.Failed -> render(failure(outcome))
        }
    }

    private fun failure(failure: Outcome.Failed): String {
        val category = when (failure.error) {
            Error.SYNTAX -> R.string.ai_local_syntax
            Error.INVALID_UNICODE -> R.string.ai_local_unicode
            Error.UNKNOWN_VARIABLE -> R.string.ai_local_variable
            Error.DUPLICATE_FIELD -> R.string.ai_local_duplicate
            Error.TYPE_MISMATCH -> R.string.ai_local_type
            Error.MISSING_FIELD -> R.string.ai_local_field
            Error.NUMBER_RANGE -> R.string.ai_local_number
            Error.DIVISION_BY_ZERO -> R.string.ai_local_division
            Error.INPUT_SIZE -> R.string.ai_local_input_size
            Error.DEPTH, Error.NODES, Error.COLLECTION -> R.string.ai_local_structure
            Error.STEPS, Error.MEMORY -> R.string.ai_local_work
            Error.OUTPUT_SIZE -> R.string.ai_local_output_size
            Error.TIMEOUT -> R.string.ai_local_timeout
            Error.STOPPED -> R.string.ai_local_stopped
        }
        val label = context.getString(category)
        val offset = failure.offset ?: return label
        val position = if (failure.input == LocalProgram.Input.PARAMETERS) R.string.ai_local_parameter_position
            else R.string.ai_local_source_position
        return label + "\n" + context.getString(position, offset + 1)
    }

    private fun render(message: CharSequence?, json: String? = null) {
        this.message = message
        renderStatus()
        result.text = json
        result.visibility = if (json == null) GONE else VISIBLE
    }

    private fun renderStatus() {
        status.text = if (available) message else context.getText(R.string.ai_local_unavailable)
        status.visibility = if (status.text.isNullOrEmpty()) GONE else VISIBLE
    }

    private fun field(edit: LocalWorkbenchField, label: Int) = TextInputLayout(context).apply {
        hint = context.getText(label)
        addView(edit)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
    }

    private fun editor(id: Int, limit: Int) = LocalWorkbenchField(context).apply {
        this.id = id
        limitTo(limit)
    }

    private fun button(id: Int, label: Int) = MaterialButton(context).apply {
        this.id = id
        setText(label)
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        maxLines = 2
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
