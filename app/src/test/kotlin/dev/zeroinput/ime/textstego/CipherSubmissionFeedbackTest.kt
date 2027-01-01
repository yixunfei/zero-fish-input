package dev.zeroinput.ime.textstego

import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.core.view.descendants
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ui.CipherAction
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CipherSubmissionFeedbackTest {
    @Test fun runningFromBodyReturnsToTheBlockedCredentialBeforeBackspace() = withPanel { workspace, view, notices ->
        val key = "A".repeat(1024)
        val body = "sample"
        workspace.type(KeyboardAction.LiteralText(body))
        view.act(CipherAction.CREDENTIAL)
        workspace.type(KeyboardAction.LiteralText(key))
        workspace.type(KeyboardAction.LiteralText("!"))
        view.act(CipherAction.BODY, CipherAction.REVEAL, CipherAction.RUN)
        assertEquals(R.string.cipher_key_limit, notices.last())
        assertTrue(view.label(UiR.string.cipher_credential).isSelected)
        assertTrue(view.field(UiR.string.cipher_body_hint).text.all { it == '•' })
        assertTrue(view.field(UiR.string.cipher_credential_hint).text.all { it == '•' })
        workspace.type(KeyboardAction.Backspace)
        view.act(CipherAction.REVEAL)
        assertTrue(view.field(UiR.string.cipher_credential_hint).text.toString() == key)
        view.act(CipherAction.BODY, CipherAction.REVEAL)
        assertTrue(view.field(UiR.string.cipher_body_hint).text.toString() == body)
    }

    @Test fun runningFromCredentialReturnsToTheBlockedBodyAndPreservesBothFields() = withPanel { workspace, view, notices ->
        val body = "A".repeat(2047)
        workspace.type(KeyboardAction.LiteralText(body))
        workspace.type(KeyboardAction.LiteralText("汉"))
        workspace.type(KeyboardAction.LiteralText("!"))
        assertTrue(view.cipherPanel.descendants.filterIsInstance<TextView>()
            .any { it.text.toString() == view.context.getString(R.string.stego_secret_length_limit) })
        view.act(CipherAction.CREDENTIAL)
        workspace.type(KeyboardAction.LiteralText("key"))
        view.act(CipherAction.REVEAL, CipherAction.RUN)
        assertEquals(R.string.stego_secret_length_limit, notices.last())
        assertTrue(view.label(UiR.string.cipher_body).isSelected)
        assertTrue(view.field(UiR.string.cipher_credential_hint).text.all { it == '•' })
        workspace.type(KeyboardAction.Backspace)
        view.act(CipherAction.REVEAL)
        assertTrue(view.field(UiR.string.cipher_body_hint).text.toString() == body + "!")
        view.act(CipherAction.CREDENTIAL, CipherAction.REVEAL)
        assertTrue(view.field(UiR.string.cipher_credential_hint).text.toString() == "key")
    }

    @Test fun ciphertextUsesTheSameCharacterOrByteWarningAtEntryAndSubmission() = withPanel { workspace, view, notices ->
        view.act(CipherAction.DECRYPT)
        for ((text, warning) in listOf("a".repeat(8192) to R.string.cipher_carrier_chars_limit,
            "汉".repeat(5461) + "a" to R.string.cipher_carrier_bytes_limit)) {
            notices.clear()
            view.act(CipherAction.BODY, CipherAction.CLEAR)
            workspace.type(KeyboardAction.LiteralText(text))
            workspace.type(KeyboardAction.LiteralText("!"))
            view.act(CipherAction.CREDENTIAL, CipherAction.RUN)
            assertEquals(listOf(warning, warning), notices)
            assertTrue(view.label(UiR.string.cipher_carrier).isSelected)
            workspace.type(KeyboardAction.Backspace)
            assertTrue(view.field(UiR.string.cipher_carrier_hint).text.toString() == text)
        }
    }

    private fun ZeroInputView.act(vararg actions: CipherAction) = actions.forEach { cipherPanel.onAction(it) }
    private fun ZeroInputView.field(id: Int) = cipherPanel.descendants.filterIsInstance<TextView>()
        .single { it.hint?.toString() == context.getString(id) }
    private fun ZeroInputView.label(id: Int) = cipherPanel.descendants.filterIsInstance<TextView>()
        .single { it.text.toString() == context.getString(id) }

    private fun withPanel(check: (CipherWorkspace, ZeroInputView, MutableList<Int>) -> Unit) {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val view = ZeroInputView(ContextThemeWrapper(app, R.style.Theme_ZeroInput))
        val notices = mutableListOf<Int>()
        view.openCipher()
        val workspace = CipherWorkspace({ app.graph }, Handler(Looper.getMainLooper()), view, { true },
            { error("Blocked draft reached an editor") }, { notices += it }, {}, {}, { _, _ -> }, { _, _ -> })
        try {
            workspace.open(InputLanguage.ENGLISH, ChineseInputOptions(), null, null, null)
            check(workspace, view, notices)
        } finally {
            workspace.close()
            view.release()
        }
    }
}
