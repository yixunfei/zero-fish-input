package dev.zeroinput.ime.ai.workflow

import android.content.Context
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.os.Build
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputLayout
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ai.AiFileTools
import dev.zeroinput.ime.ai.LocalWorkbenchField
import dev.zeroinput.ime.ai.workflow.AiLocalWorkflowActivity.Phase

internal object LocalWorkflowExample {
    const val COLUMNS = "name:text\nquantity:decimal\nprice:decimal"
    val steps = """
        chosen(rows) = filter(input.rows, item => item.quantity >= 2)
        totals(chosen) = map(input.chosen, item => item.quantity * item.price)
        summary(totals) = { amount: sum(input.totals) }
    """.trimIndent()
}

internal class AiLocalWorkflowView(context: Context) : ScrollView(context) {
    private val columns = field(R.id.ai_workflow_columns, 2_048)
    private val steps = field(R.id.ai_workflow_steps, 16_384)
    private val toolbar = MaterialToolbar(context).apply {
        setTitle(dev.zeroinput.ime.ui.R.string.ai_local_workflow)
        setNavigationIcon(R.drawable.ic_arrow_back)
        setNavigationContentDescription(R.string.navigate_up)
    }
    private val example = button(R.id.ai_workflow_template, R.string.ai_workflow_template)
    private val review = button(R.id.ai_workflow_review, R.string.ai_workflow_review)
    private val pickRead = button(R.id.ai_workflow_pick_read, R.string.ai_workflow_pick_read)
    private val read = button(R.id.ai_workflow_read, R.string.ai_workflow_read)
    private val pickWrite = button(R.id.ai_workflow_pick_write, R.string.ai_workflow_pick_write)
    private val write = button(R.id.ai_workflow_write, R.string.ai_workflow_write)
    private val stop = button(R.id.ai_workflow_stop, R.string.ai_workflow_stop)
    private val stage = TextView(context).apply {
        id = R.id.ai_workflow_status
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val result = TextView(context).apply {
        id = R.id.ai_workflow_result
        typeface = Typeface.MONOSPACE
        isSaveEnabled = false
        if (Build.VERSION.SDK_INT >= 29) breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
    }
    private var status: Int? = null

    init {
        isFillViewport = true
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(16), 0, dp(16), dp(16))
            addView(toolbar)
            addView(example)
            addView(labeled(columns, R.string.ai_workflow_columns))
            addView(labeled(steps, R.string.ai_workflow_steps))
            listOf(review, stage, result, pickRead, read, pickWrite, write, stop).forEach { addView(it) }
            requestFocus()
        })
    }

    fun bind(onBack: () -> Unit, onTemplate: () -> Unit, onReview: () -> Unit,
        onReadPicker: () -> Unit, onRead: () -> Unit, onWritePicker: () -> Unit, onWrite: () -> Unit,
        onStop: () -> Unit, onEdit: () -> Unit, onLimit: () -> Unit) {
        toolbar.setNavigationOnClickListener { onBack() }
        example.setOnClickListener { onTemplate() }
        review.setOnClickListener { onReview() }
        pickRead.setOnClickListener { onReadPicker() }
        read.setOnClickListener { onRead() }
        pickWrite.setOnClickListener { onWritePicker() }
        write.setOnClickListener { onWrite() }
        stop.setOnClickListener { onStop() }
        listOf(columns, steps).forEach { field ->
            field.onContentChange {
                if (hasValidationNotice()) {
                    status = null
                    if (field.isEnabled) {
                        stage.text = null
                        visible(stage, false)
                    }
                }
                onEdit()
            }
            field.onLimit = onLimit
        }
    }

    private fun hasValidationNotice() = when (status) {
        R.string.ai_workflow_invalid_template, R.string.ai_workflow_invalid_csv,
        R.string.ai_workflow_empty_csv, R.string.ai_workflow_large_csv,
        R.string.ai_workflow_csv_encoding, R.string.ai_workflow_busy -> true
        else -> false
    }

    fun draft() = columns.text.toString() to steps.text.toString()
    fun loadExample() {
        columns.setText(LocalWorkflowExample.COLUMNS)
        steps.setText(LocalWorkflowExample.steps)
    }

    fun erase() {
        columns.setText("")
        steps.setText("")
    }

    fun notice(res: Int?) { status = res }

    fun present(phase: Phase, allowed: Boolean,
        input: WorkflowDocument?, destination: WorkflowDocument?, json: String?) {
        columns.isEnabled = allowed
        steps.isEnabled = allowed
        visible(example, allowed && phase == Phase.EDIT)
        visible(review, allowed && phase == Phase.EDIT)
        visible(pickRead, allowed && phase in setOf(Phase.READY, Phase.APPROVE_READ))
        visible(read, allowed && phase == Phase.APPROVE_READ)
        visible(pickWrite, allowed && phase in setOf(Phase.PREVIEW, Phase.APPROVE_WRITE))
        visible(write, allowed && phase == Phase.APPROVE_WRITE)
        visible(stop, allowed && phase != Phase.EDIT)
        stage.text = when {
            !allowed -> context.getText(R.string.ai_local_unavailable)
            phase == Phase.EDIT -> status?.let(context::getText)
            phase == Phase.READY -> context.getText(R.string.ai_workflow_ready)
            phase == Phase.APPROVE_READ && input != null ->
                context.getString(R.string.ai_workflow_read_review, title(input), input.authority)
            phase == Phase.PREVIEW -> context.getText(R.string.ai_workflow_save_explanation)
            phase == Phase.APPROVE_WRITE && destination != null ->
                context.getString(R.string.ai_workflow_write_review, title(destination), destination.authority)
            else -> context.getText(R.string.ai_local_running)
        }
        visible(stage, !stage.text.isNullOrEmpty())
        result.text = if (allowed) json else null
        visible(result, !result.text.isNullOrEmpty())
    }

    private fun title(document: WorkflowDocument) =
        document.title.takeIf(String::isNotEmpty)?.let(AiFileTools::previewLiteral)
            ?: context.getString(R.string.ai_tool_selected_document)

    private fun visible(view: android.view.View, show: Boolean) {
        view.visibility = if (show) VISIBLE else GONE
    }

    private fun field(id: Int, limit: Int) = LocalWorkbenchField(context).apply {
        this.id = id
        limitTo(limit)
    }

    private fun labeled(field: LocalWorkbenchField, label: Int) = TextInputLayout(context).apply {
        hint = context.getText(label)
        addView(field)
    }

    private fun button(id: Int, label: Int) = MaterialButton(context).apply {
        this.id = id
        setText(label)
        minHeight = dp(48)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
