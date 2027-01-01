package dev.zeroinput.ime.ai.device

import dev.zeroinput.ai.api.DeviceElement
import java.security.MessageDigest
import java.util.IdentityHashMap

/** Service-local identity checks for the current bounded snapshot. Never retain aggregate text. */
internal class DeviceScrollLabels {
    // Snapshot construction preserves each element instance. Equal-looking entries from
    // another frame must not inherit an earlier frame's masked scroll target.
    private var hidden = IdentityHashMap<DeviceElement, ByteArray>()

    fun redact(elements: List<DeviceElement>): List<DeviceElement> {
        val protectedRefs = elements.filter { it.editable || it.sensitive || it.password }.map { it.ref }
        val next = IdentityHashMap<DeviceElement, ByteArray>()
        val result = elements.map { element ->
            val prefix = element.ref + "."
            val masked = protectedRefs.any { it.startsWith(prefix) }
            val target = if (masked) {
                val unsafe = element.sensitive || element.scrollable && DeviceAgentSafety.blockedPointerEffect(element.label)
                element.copy(label = null, text = null, sensitive = unsafe,
                    imeActionLabel = if (unsafe) null else element.imeActionLabel)
            } else element
            if (target.scrollable && target.enabled && !target.editable && !target.sensitive &&
                !target.password && target.label == null && target.text == null) {
                next[target] = fingerprint(element.label)
            }
            target
        }
        synchronized(this) {
            clear()
            hidden = next
        }
        return result
    }

    @Synchronized
    fun matches(element: DeviceElement, description: String?): Boolean {
        if (element.label != null || element.text != null) return element.label == description
        val expected = hidden[element] ?: return false
        val actual = fingerprint(description)
        return try { expected.contentEquals(actual) } finally { actual.fill(0) }
    }

    @Synchronized
    fun clear() {
        hidden.values.forEach { it.fill(0) }
        hidden.clear()
    }

    private fun fingerprint(label: String?): ByteArray {
        if (label == null) return ByteArray(0)
        // Match the same UTF-16 units as String equality, without encoding replacement characters.
        val digest = MessageDigest.getInstance("SHA-256")
        for (character in label) {
            digest.update((character.code ushr 8).toByte())
            digest.update(character.code.toByte())
        }
        return digest.digest()
    }
}
