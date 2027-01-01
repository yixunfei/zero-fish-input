package dev.zeroinput.ime.ai.device

import dev.zeroinput.ai.api.DeviceBounds
import dev.zeroinput.ai.api.DeviceElement
import dev.zeroinput.ai.api.DeviceScreenSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceScrollLabelsTest {
    private val labels = DeviceScrollLabels()
    private val list = DeviceElement(
        "0.2", "ScrollView", "Public list", null, DeviceBounds(0, 0, 300, 400),
        clickable = false, longClickable = false, scrollable = true, editable = false,
        password = false, sensitive = false, enabled = true,
    )
    private val search = list.copy(
        ref = "0.2.0.1", role = "EditText", label = "Public search", editable = true, scrollable = false,
    )

    @Test fun hiddenLabelMatchesOnlyItsOriginalScrollContainer() {
        val elements = labels.redact(listOf(list, search))
        val snapshot = DeviceScreenSnapshot("com.example.fixture", 5, elements = elements)
        val target = snapshot.elements.first()
        assertNull(target.label)
        assertNull(target.text)
        assertTrue(labels.matches(target, list.label))
        assertFalse(labels.matches(target, null))
        assertFalse(labels.matches(target, "Another list"))
        assertFalse(labels.matches(target.copy(), list.label))
        assertTrue(requireNotNull(DeviceListWorkflow.create("Marker")).scroll(snapshot, "call") != null)
    }

    @Test fun noLabelMatchesEmptyButNeverANewDescription() {
        for (children in listOf(emptyList(), listOf(search))) {
            val target = labels.redact(listOf(list.copy(label = null)) + children).first()
            assertTrue(labels.matches(target, null))
            assertFalse(labels.matches(target, list.label))
        }
    }

    @Test fun visibleLabelsWithoutAnEditableDescendantStillCompareExactly() {
        val target = labels.redact(listOf(list, search.copy(ref = "0.20.1"))).first()
        assertTrue(target.label == list.label)
        assertTrue(labels.matches(target, list.label))
        assertFalse(labels.matches(target, null))
        assertFalse(labels.matches(target, "Another list"))
    }

    @Test fun replacementAndRevocationForgetHiddenLabels() {
        val first = labels.redact(listOf(list, search)).first()
        val next = labels.redact(listOf(list, search)).first()
        assertFalse(labels.matches(first, list.label))
        assertTrue(labels.matches(next, list.label))
        labels.clear()
        assertFalse(labels.matches(next, list.label))
    }

    @Test fun maskingDoesNotMakeAnUnsafeActionEligible() {
        val target = labels.redact(listOf(list.copy(label = "Delete"), search)).first()
        assertNull(target.label)
        assertTrue(target.sensitive)
        assertFalse(labels.matches(target, "Delete"))
    }
}
