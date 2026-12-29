package dev.zeroinput.ime.ai.device

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.ViewCompat
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class DeviceInteractionTest {
    @Test fun failureExpiryRejectionAndSuccessHaveDistinctUserLabels() {
        assertEquals(4, DeviceActionResultStatus.entries.map(DeviceTaskTimelineView::resultLabel).toSet().size)
        val text = DeviceAgentDescriptions()
        assertNotEquals(text.status(DeviceAgentState.FAILED), text.status(DeviceAgentState.PAUSED))
        assertNotEquals(text.status(DeviceAgentState.REVOKED), text.status(DeviceAgentState.PAUSED))
    }

    @Test fun capabilityProjectionCannotConvertUnsupportedOrDisabledToReady() {
        for (permission in listOf(false, true)) for (enabled in listOf(false, true)) {
            assertEquals(DeviceCapabilityOverview.Availability.UNSUPPORTED,
                DeviceCapabilityOverview.availability(enabled, false, permission))
        }
        assertEquals(DeviceCapabilityOverview.Availability.DISABLED, DeviceCapabilityOverview.availability(false, true, true))
        assertEquals(DeviceCapabilityOverview.Availability.PERMISSION_REQUIRED, DeviceCapabilityOverview.availability(true, true, false))
        assertEquals(DeviceCapabilityOverview.Availability.READY, DeviceCapabilityOverview.availability(true, true, true))
    }

    @Test fun appSearchMatchesLocalLabelsAndPackagesWithoutExpandingInputList() {
        val choices = listOf(DeviceAgentAppChoice("Public Notes", "public.notes"), DeviceAgentAppChoice("Camera", "public.camera"))
        assertEquals(listOf(choices[0]), DeviceAppChoiceDialog.filter(choices, " NOTES "))
        assertEquals(listOf(choices[1]), DeviceAppChoiceDialog.filter(choices, "public.camera"))
        assertTrue(DeviceAppChoiceDialog.filter(choices, "absent").isEmpty())
    }

    @Test fun repeatedStateDoesNotDuplicateRowsAndHistoryStaysBounded() {
        val view = DeviceTaskTimelineView(ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput))
        val event = DeviceAgentEvent.State(DeviceAgentState.OBSERVING, "Public state")
        view.append(event); view.append(event)
        assertEquals(1, view.childCount)
        repeat(DeviceAgentLimits.MAX_EVENT_HISTORY + 3) { view.append(DeviceAgentEvent.ActionFinished(DeviceActionResult("call-$it", DeviceActionResultStatus.SUCCESS, "Public result"))) }
        assertEquals(DeviceAgentLimits.MAX_EVENT_HISTORY, view.childCount)
        view.clear()
        assertEquals(0, view.childCount)
    }

    @Test fun statusRowsHaveNoActionAndDetailButtonsExposeTheirCurrentState() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)
        val view = DeviceTaskTimelineView(context)
        for (state in listOf(DeviceAgentState.OBSERVING, DeviceAgentState.COMPLETED)) {
            view.append(DeviceAgentEvent.State(state, "Public state"))
            val row = view.getChildAt(view.childCount - 1) as ViewGroup
            assertEquals(1, row.childCount)
            val title = row.getChildAt(0) as TextView
            assertTrue(title.text.isNotBlank())
            assertFalse(title.isClickable)
            assertNull(title.contentDescription)
            assertNull(ViewCompat.getStateDescription(title))
        }
        view.append(DeviceAgentEvent.Completed("Public result"))
        val row = view.getChildAt(view.childCount - 1) as ViewGroup
        val button = row.getChildAt(0)
        val detail = row.getChildAt(1)
        val collapsed = context.getString(R.string.ai_timeline_details_collapsed)
        assertEquals(collapsed, ViewCompat.getStateDescription(button))
        assertEquals(View.GONE, detail.visibility)
        assertTrue(button.performClick())
        assertEquals(context.getString(R.string.ai_timeline_details_expanded), ViewCompat.getStateDescription(button))
        assertEquals(View.VISIBLE, detail.visibility)
        assertTrue(button.performClick())
        assertEquals(collapsed, ViewCompat.getStateDescription(button))
        assertEquals(View.GONE, detail.visibility)
    }

    @Test fun identicalStateInANewTaskReplacesAllPreviousRowsBeforeDeduplication() {
        val view = DeviceTaskTimelineView(ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput))
        val state = DeviceAgentEvent.State(DeviceAgentState.OBSERVING, "Public state")
        view.append(DeviceAgentEvent.TaskApprovalRequired("review", "Public task"))
        view.append(state)
        assertEquals(2, view.childCount)
        val previous = view.getChildAt(1)
        view.append(state, newTask = true)
        view.append(state)
        assertEquals(1, view.childCount)
        assertNotSame(previous, view.getChildAt(0))
    }

    @Test fun replayAndPendingDeliveryOfSameOutcomeProduceOneRow() {
        val view = DeviceTaskTimelineView(ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput))
        for (event in listOf(DeviceAgentEvent.Failed("Public failure"), DeviceAgentEvent.Completed("Public result"))) {
            view.clear()
            view.append(event); view.append(event)
            assertEquals(1, view.childCount)
        }
    }
}
