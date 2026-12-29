package dev.zeroinput.ime.ai

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.userdata.AiConfiguration
import dev.zeroinput.userdata.AiProviderProfile
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiNativePromptViewTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)
    private val view = AiNativePromptView(context)
    private val field = view.findViewById<EditText>(R.id.ai_native_prompt)
    private val send = label(R.string.ai_native_send) as Button
    private val configured = AiConfiguration(enabled = true, networkAllowed = true, selectedProviderId = "test",
        providers = listOf(AiProviderProfile("test", "Test", "https://example.invalid", "", listOf("model"),
            "model", keyConfigured = true)))

    @Test fun loadingFailureAndMissingConfigurationExplainWhatToDoWithoutSending() {
        var opens = 0
        view.onSettings = { opens++ }
        view.onSend = { fail() }
        field.setText("draft")
        label(R.string.ai_assistant_configuration_loading)
        assertFalse(send.isEnabled)
        val cases = listOf(
            nativeAssistantReadiness(configured, readFailed = true) to R.string.ai_assistant_configuration_failed,
            nativeAssistantReadiness(AiConfiguration()) to R.string.ai_assistant_disabled,
            nativeAssistantReadiness(configured.copy(networkAllowed = false)) to R.string.ai_assistant_network_disabled,
            nativeAssistantReadiness(configured.copy(selectedProviderId = null)) to R.string.ai_assistant_configuration_required,
        )
        for ((state, message) in cases) {
            view.readiness(state)
            label(message)
            assertFalse(send.isEnabled)
            send.performClick()
            label(UiR.string.ai_chat_open_settings).performClick()
        }
        assertEquals(cases.size, opens)
        assertTrue(field.text.contentEquals("draft"))
    }

    @Test fun sendRequiresAReadyIdleSessionAndANonblankQuestionEvenAfterStopOrClear() {
        val sent = mutableListOf<String>()
        view.onSend = { sent += it }
        view.readiness(nativeAssistantReadiness(configured))
        label(R.string.ai_native_notice)
        for (blank in listOf("", " \n  ")) {
            field.setText(blank)
            assertFalse(send.isEnabled)
            send.performClick()
        }
        field.setText(" question ")
        assertTrue(send.isEnabled)
        send.performClick()
        view.running(true)
        assertFalse(send.isEnabled)
        send.performClick()
        view.running(false)
        assertTrue(send.isEnabled)
        view.clear()
        assertFalse(send.isEnabled)
        assertTrue(field.text.isEmpty())
        field.setText("next")
        assertFalse(send.isEnabled)
        assertEquals(listOf("question"), sent)
    }

    private fun label(id: Int) = visible(view).filterIsInstance<TextView>().single {
        it.text.toString() == context.getString(id)
    }

    private fun visible(node: View): List<View> = if (node.visibility != View.VISIBLE) emptyList() else
        listOf(node) + if (node is ViewGroup) (0 until node.childCount).flatMap { visible(node.getChildAt(it)) } else emptyList()
}
