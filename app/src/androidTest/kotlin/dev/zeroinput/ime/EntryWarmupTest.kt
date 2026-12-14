package dev.zeroinput.ime

import android.app.Activity
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.zeroinput.engine.rime.RimeRuntimeState
import dev.zeroinput.ime.ai.AiAssistantActivity
import dev.zeroinput.ime.ai.AiAssistantLauncherActivity
import dev.zeroinput.ime.settings.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/** Run each entry in a new process with no prior conversion demand. */
@RunWith(AndroidJUnit4::class)
class EntryWarmupTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph = (context.applicationContext as ZeroInputApplication).graph

    @Test fun settingsLaunchRequestsZeroRimeOrAssociationWork() =
        verifyBrowseEntry(MainActivity::class.java, MainActivity::class.java)

    @Test fun standaloneAssistantLaunchRequestsZeroRimeOrAssociationWork() {
        val component = ComponentName(context, AiAssistantLauncherActivity::class.java)
        val manager = context.packageManager
        val original = manager.getComponentEnabledSetting(component)
        try {
            manager.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP)
            verifyBrowseEntry(AiAssistantLauncherActivity::class.java, AiAssistantActivity::class.java)
        } finally {
            manager.setComponentEnabledSetting(component, original, PackageManager.DONT_KILL_APP)
        }
    }

    private fun verifyBrowseEntry(entry: Class<out Activity>, expected: Class<out Activity>) {
        val transitions = ConcurrentLinkedQueue<RimeRuntimeState>()
        val deployment = context.noBackupFilesDir.resolve("rime")
        val deploymentExisted = deployment.exists()
        graph.rime.runtime.addStateListener { transitions.add(it) }.use {
            context.startActivity(Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(context, entry)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val activity = awaitResumed(expected)
            assertNotNull("Expected launcher destination must resume", activity)
            try {
                instrumentation.waitForIdleSync()
                graph.engineExecutor.submit {}.get(30, TimeUnit.SECONDS)
                instrumentation.waitForIdleSync()
                assertEquals("Rime must stay uninitialized throughout browsing",
                    listOf(RimeRuntimeState.NOT_INITIALIZED), transitions.toList())
                assertFalse("No association-index load may be submitted", graph.associationWarmupRequested)
                assertEquals("Browsing must leave deployment directory presence unchanged",
                    deploymentExisted, deployment.exists())
            } finally {
                instrumentation.runOnMainSync { activity?.finish() }
            }
        }
    }

    private fun awaitResumed(expected: Class<out Activity>): Activity? {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var matched: Activity? = null
            instrumentation.runOnMainSync {
                matched = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED).firstOrNull(expected::isInstance)
            }
            if (matched != null) return matched
            SystemClock.sleep(25)
        }
        return null
    }
}
