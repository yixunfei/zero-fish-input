package dev.zeroinput.ime.ai.device

import dev.zeroinput.ai.api.DeviceActionCall
import dev.zeroinput.ime.ai.takeWholeCodePoints

/** Bound only new values. The existing title of an update is an exact lookup key. */
internal object DeviceCalendarWrite {
    const val TITLE_LIMIT = 128
    const val DESCRIPTION_LIMIT = 256

    fun forApproval(call: DeviceActionCall): DeviceActionCall {
        val title = when (call.toolName) {
            "create_calendar_event" -> "title"
            "update_calendar_event" -> "new_title"
            else -> return call
        }
        return call.copy(arguments = call.arguments.mapValues { (key, value) ->
            when (key) {
                title -> value.takeWholeCodePoints(TITLE_LIMIT).also { require(it.isNotBlank()) }
                "description" -> value.takeWholeCodePoints(DESCRIPTION_LIMIT).also { require(it.isNotBlank()) }
                else -> value
            }
        })
    }
}
