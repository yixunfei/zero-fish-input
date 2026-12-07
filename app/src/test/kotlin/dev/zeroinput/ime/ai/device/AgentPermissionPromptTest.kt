package dev.zeroinput.ime.ai.device

import android.app.Activity
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import dev.zeroinput.ime.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AgentPermissionPromptTest {
    @Test fun onlyAnExplicitStillEligibleConfirmationRequestsPermission() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val context = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
            var enabled = false
            var granted = false
            var requests = 0
            var existing = 0
            fun open() = confirmAgentPermission(context, "Camera", "Capture", { enabled }, { granted },
                { existing++ }, { requests++ })
            fun respond(dialog: AlertDialog, button: Int) {
                dialog.getButton(button).performClick()
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertNull(open())
            enabled = true
            respond(checkNotNull(open()), AlertDialog.BUTTON_NEGATIVE)
            val stale = checkNotNull(open())
            enabled = false
            respond(stale, AlertDialog.BUTTON_POSITIVE)
            assertEquals(0, requests)
            enabled = true
            respond(checkNotNull(open()), AlertDialog.BUTTON_POSITIVE)
            assertEquals(1, requests)
            granted = true
            assertNull(open())
            assertEquals(1, existing)
            assertEquals(1, requests)
        } finally { owner.pause().stop().destroy() }
    }
}
