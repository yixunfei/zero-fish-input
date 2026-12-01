package dev.zeroinput.ime.ai.device

import dev.zeroinput.ai.api.DeviceActionCall
import dev.zeroinput.ai.api.DeviceScreenSnapshot

/** The fixed local route can ask for one explicit downward scroll and compare one plain marker. */
internal class DeviceListWorkflow private constructor(private val marker: String) {
    fun accepts(snapshot: DeviceScreenSnapshot): Boolean =
        !snapshot.incomplete && !snapshot.hasScreenshot && snapshot.elements.none { it.password || it.sensitive }

    fun scroll(snapshot: DeviceScreenSnapshot, callId: String): DeviceActionCall? {
        val list = snapshot.elements.singleOrNull { it.scrollable && it.enabled && !it.editable } ?: return null
        return DeviceActionCall(callId, "scroll", snapshot.snapshotId,
            mapOf("element_ref" to list.ref, "direction" to "down"), round = 0)
    }

    fun matches(snapshot: DeviceScreenSnapshot): Boolean =
        snapshot.elements.any { !it.editable && it.text == marker }

    override fun toString() = "DeviceListWorkflow(redacted)"

    companion object {
        const val MAX_MARKER_CHARS = 80

        fun create(marker: String): DeviceListWorkflow? {
            if (marker.length !in 1..MAX_MARKER_CHARS || marker.first().isWhitespace() || marker.last().isWhitespace() ||
                marker.any(Char::isISOControl)) return null
            var index = 0
            while (index < marker.length) {
                val char = marker[index++]
                if (char.isHighSurrogate()) {
                    if (index == marker.length || !marker[index++].isLowSurrogate()) return null
                } else if (char.isLowSurrogate()) return null
            }
            return DeviceListWorkflow(marker)
        }
    }
}
