package dev.zeroinput.ime.ai.device

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isGone
import androidx.core.view.isNotEmpty
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ai.takeWholeCodePoints

/** Bounded presentation only. No tool arguments are reconstructed or executed by a row. */
internal class DeviceTaskTimelineView(context: Context) : LinearLayout(context) {
    private val descriptions = DeviceAgentDescriptions(context)
    private var lastState: DeviceAgentState? = null
    init { orientation = VERTICAL; isSaveEnabled = false }

    fun clear() { removeAllViews(); lastState = null }

    fun append(event: DeviceAgentEvent, newTask: Boolean = false) {
        if (newTask) clear()
        if (event is DeviceAgentEvent.State && event.state == lastState) return
        val repeatsOutcome = event is DeviceAgentEvent.Completed && lastState == DeviceAgentState.COMPLETED ||
            event is DeviceAgentEvent.Failed && lastState == DeviceAgentState.FAILED
        if (repeatsOutcome && isNotEmpty()) removeViewAt(childCount - 1)
        lastState = when (event) {
            is DeviceAgentEvent.State -> event.state
            is DeviceAgentEvent.Completed -> DeviceAgentState.COMPLETED
            is DeviceAgentEvent.Failed -> DeviceAgentState.FAILED
            else -> null
        }
        val title = when (event) {
            is DeviceAgentEvent.State -> descriptions.status(event.state)
            is DeviceAgentEvent.ApprovalRequired -> descriptions.actionTitle
            is DeviceAgentEvent.TaskApprovalRequired -> descriptions.taskTitle
            is DeviceAgentEvent.ActionFinished -> context.getString(resultLabel(event.result.status))
            is DeviceAgentEvent.Completed -> descriptions.completed
            is DeviceAgentEvent.Failed -> event.message
        }
        val detail = when (event) {
            is DeviceAgentEvent.State -> ""
            is DeviceAgentEvent.ApprovalRequired -> event.description
            is DeviceAgentEvent.TaskApprovalRequired -> event.description
            is DeviceAgentEvent.ActionFinished -> event.result.summary
            is DeviceAgentEvent.Completed -> event.message
            is DeviceAgentEvent.Failed -> context.getString(R.string.ai_task_failure_hint)
        }.takeWholeCodePoints(if (event is DeviceAgentEvent.Completed) DeviceAgentLimits.MAX_MESSAGE_CHARS
            else DeviceAgentLimits.MAX_TOOL_RESULT_CHARS)
        val row = LinearLayout(context).apply { orientation = VERTICAL; isSaveEnabled = false }
        if (detail.isBlank()) {
            row.addView(TextView(context).apply {
                text = title
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                minHeight = (48 * resources.displayMetrics.density).toInt()
                isSaveEnabled = false
            })
        } else {
            addDetails(row, title, detail)
        }
        addView(row)
        while (childCount > DeviceAgentLimits.MAX_EVENT_HISTORY) removeViewAt(0)
    }

    private fun addDetails(row: LinearLayout, title: String, detail: String) {
        val details = TextView(context).apply {
            text = detail; textSize = 14f; visibility = View.GONE; isSaveEnabled = false
        }
        row.addView(MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = title; isAllCaps = false; minHeight = (48 * resources.displayMetrics.density).toInt()
            isSaveEnabled = false
            contentDescription = context.getString(R.string.ai_task_details, title)
            fun updateState() {
                ViewCompat.setStateDescription(this, context.getString(if (details.isGone)
                    R.string.ai_timeline_details_collapsed else R.string.ai_timeline_details_expanded))
            }
            updateState()
            setOnClickListener {
                details.isGone = !details.isGone
                updateState()
            }
        })
        row.addView(details)
    }

    companion object {
        fun resultLabel(status: DeviceActionResultStatus): Int = when (status) {
            DeviceActionResultStatus.SUCCESS -> R.string.ai_device_agent_result_success
            DeviceActionResultStatus.REJECTED -> R.string.ai_device_agent_result_rejected
            DeviceActionResultStatus.EXPIRED -> R.string.ai_task_expired
            DeviceActionResultStatus.FAILED -> R.string.ai_task_failed
        }
    }
}
