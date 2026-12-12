package dev.zeroinput.ime.settings

import android.app.Application
import android.content.Context
import dev.zeroinput.ime.settings.SettingsRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiThinkingVisibilityPreferencesTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before fun clearDisplayPreference() {
        context.getSharedPreferences("zeroinput-ai-display", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun independentOfflineChoicesSurviveRecreationWithoutInvalidatingTheEditor() {
        val settings = SettingsRepository(context)
        val changes = mutableListOf<Unit>()
        settings.addChangeListener { changes += Unit }.use {
            settings.keyboardModel.selection = "qwen3-0-6b"
            settings.assistantModel.selection = "qwen3-1-7b"
            val restored = SettingsRepository(context)
            assertTrue(restored.keyboardModel.selection == "qwen3-0-6b")
            assertTrue(restored.assistantModel.selection == "qwen3-1-7b")
            restored.keyboardModel.forget("qwen3-0-6b")
            assertTrue(settings.keyboardModel.selection == "")
            assertTrue(settings.assistantModel.selection == "qwen3-1-7b")
            settings.clearLocalModelChoices()
            assertTrue(restored.keyboardModel.selection == null && restored.assistantModel.selection == null)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertTrue(changes.isEmpty())
    }

    @Test fun reasoningVisibilityDefaultsOnAndPersistsIndependently() {
        val settings = SettingsRepository(context)
        assertTrue(settings.aiThinkingVisible)
        settings.aiThinkingVisible = false
        assertFalse(SettingsRepository(context).aiThinkingVisible)
        settings.aiThinkingVisible = true
        assertTrue(SettingsRepository(context).aiThinkingVisible)
    }

    @Test fun reasoningVisibilityNotifiesItsOwnObserverUntilClosed() {
        val settings = SettingsRepository(context)
        val observed = mutableListOf<Boolean>()
        val editorSettings = mutableListOf<Unit>()
        settings.addChangeListener { editorSettings += Unit }.use {
            settings.observeAiThinkingVisibility { observed += it }.use {
                SettingsRepository(context).aiThinkingVisible = false
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            settings.aiThinkingVisible = true
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        org.junit.Assert.assertEquals(listOf(false), observed)
        assertTrue(editorSettings.isEmpty())
    }
}
