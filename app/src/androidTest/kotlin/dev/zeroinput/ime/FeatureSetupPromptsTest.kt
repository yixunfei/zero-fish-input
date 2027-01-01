package dev.zeroinput.ime

import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.CompoundButton
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.FeatureSetupPrompts.Target
import dev.zeroinput.ime.dictionaries.DictionaryManagerActivity
import dev.zeroinput.ime.localmodel.LocalModelSettingsActivity
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class FeatureSetupPromptsTest {
    @Test fun confirmedPromptsOnlyOpenTheirOwnSettingsOnce() = withKeyboard { owner, prompts ->
        for (target in Target.entries) {
            val launches = mutableListOf<Intent>()
            prompts.show(owner, target, { true }) { launches.add(it) }
            assertTrue(prompts.isShowing)
            val root = window(owner, target)
            val layout = root.layoutParams as WindowManager.LayoutParams
            assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG, layout.type)
            assertTrue(layout.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertTrue(layout.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            val confirm = root.findViewById<TextView>(android.R.id.button1)
            assertTrue(confirm.filterTouchesWhenObscured)
            assertTrue(launches.isEmpty())
            confirm.performClick()
            confirm.performClick()
            assertFalse(prompts.isShowing)
            val intent = launches.single()
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            assertNull(intent.data)
            assertNull(intent.clipData)
            val (component, extra) = when (target) {
                Target.AI -> MainActivity::class.java to MainActivity.EXTRA_AI_SWITCH
                Target.HANDWRITING -> DictionaryManagerActivity::class.java to DictionaryManagerActivity.EXTRA_HANDWRITING_RESOURCE
                Target.DICTATION -> LocalModelSettingsActivity::class.java to "dev.zeroinput.ime.VOICE_INPUT"
            }
            assertEquals(component.name, intent.component?.className)
            assertEquals(setOf(extra), intent.extras?.keySet().orEmpty())
            assertTrue(intent.getBooleanExtra(extra, false))
        }
    }

    @Test fun cancellationRevocationAndReplacementInvalidateOldButtons() = withKeyboard { owner, prompts ->
        var current = true
        var launches = 0
        fun present(target: Target): View {
            prompts.show(owner, target, { current }) { launches++ }
            return window(owner, target)
        }
        val first = present(Target.AI)
        val second = present(Target.HANDWRITING)
        first.findViewById<View>(android.R.id.button1).performClick()
        second.findViewById<View>(android.R.id.button2).performClick()
        second.findViewById<View>(android.R.id.button1).performClick()
        assertFalse(prompts.dismissShowing())
        val third = present(Target.DICTATION)
        current = false
        third.findViewById<View>(android.R.id.button1).performClick()
        prompts.show(owner, Target.AI, { current }) { launches++ }
        assertFalse(prompts.dismissShowing())
        current = true
        val fourth = present(Target.AI)
        assertTrue(prompts.dismissShowing())
        fourth.findViewById<View>(android.R.id.button1).performClick()
        assertEquals(0, launches)
    }

    @Test fun aiSwitchDestinationShowsTheToggleAndConsumesConflictingProviderNavigation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_AI_SWITCH, true)
            .putExtra(MainActivity.EXTRA_AI_SETTINGS, true)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                assertFalse(activity.intent.hasExtra(MainActivity.EXTRA_AI_SWITCH))
                assertFalse(activity.intent.hasExtra(MainActivity.EXTRA_AI_SETTINGS))
                val toggle = descendants(activity.window.decorView).filterIsInstance<CompoundButton>().single {
                    it.text.toString() == activity.getString(R.string.ai_enabled)
                }
                assertTrue(toggle.getGlobalVisibleRect(Rect()))
            }
        }
    }

    private fun withKeyboard(test: (View, FeatureSetupPrompts) -> Unit) {
        ActivityScenario.launch(KeyboardPreviewFixtureActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                try {
                    FeatureSetupPrompts().use { prompts -> test(activity.keyboard, prompts) }
                } finally { activity.keyboard.release() }
            }
        }
    }

    private fun window(owner: View, target: Target): View =
        WindowInspector.getGlobalWindowViews().single {
            it.findViewById<TextView>(android.R.id.message)?.text?.toString() == owner.context.getString(target.message)
        }

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(descendants(root.getChildAt(index)))
    }
}
