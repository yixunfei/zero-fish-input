package dev.zeroinput.ime

import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.textstego.StegoCryptoWorker
import dev.zeroinput.ime.textstego.CipherFileUse
import dev.zeroinput.ime.textstego.StegoHandoff
import dev.zeroinput.ime.textstego.StegoSourceActivity
import dev.zeroinput.ime.textstego.StegoVaultPlatformTest
import dev.zeroinput.ime.textstego.clickStegoVaultEntry
import dev.zeroinput.ime.clipboard.PasteEditorIdentity
import dev.zeroinput.ime.ui.CipherAction
import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.StegoAction
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.security.message.JweText
import dev.zeroinput.security.message.EnhancedText
import dev.zeroinput.security.message.MessageCipher
import dev.zeroinput.security.message.MessageKdf
import dev.zeroinput.security.message.MessageStage
import dev.zeroinput.security.message.XianyuText
import dev.zeroinput.security.message.MessageCredential
import dev.zeroinput.security.message.MessageCredentialMode
import dev.zeroinput.security.message.MessageLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class CipherInputIntegrationTest {
    private val graph get() = (Device.context.applicationContext as ZeroInputApplication).graph
    private val body = "  公开文本 🌐\r\ne\u0301  "
    private val password = "public cipher fixture"

    @Test fun enhancedTextCommitsOnceAndDecryptsOnlyInTheKeyboard() = roundTrip(CipherAction.ENHANCED)

    @Test fun compatibleTextAcceptsASingleCharacterPasswordAndShowsTheWarning() =
        roundTrip(CipherAction.JWE, "字")

    @Test fun xianyuTextCommitsOneEnvelopeAndRestoresExactWhitespace() = roundTrip(CipherAction.XIANYU)

    @Test fun disablingVaultPasteRemovesTheSourceEvenWhenTheVaultIsEnabled() {
        withPasteSources(vault = false, system = true) { activity ->
            Device.onMain {
                val view = keyboard()
                view.onCipherRequested(false)
                view.cipherPanel.onAction(CipherAction.DECRYPT)
                view.typePassword(password)
                val credential = views(view.cipherPanel).filterIsInstance<TextView>().single {
                    it.hint == view.context.getString(UiR.string.cipher_credential_hint)
                }
                assertFalse(credential.isLongClickable)
                assertTrue(button(view.cipherPanel, UiR.string.cipher_paste).performClick())
            }
            Device.await { Device.findText(Device.context.getString(R.string.stego_paste_system)) != null }
            assertTrue(Device.findText(Device.context.getString(R.string.stego_paste_vault)) == null)
            Device.onMain {
                keyboard().closeAuxiliaryInput()
                assertTrue(activity.editor.text.isEmpty())
            }
            Device.await { Device.findText(Device.context.getString(R.string.stego_paste_system)) == null }
        }
    }

    @Test fun authenticatedPlaintextReturnsMaskedOnlyToAFreshCipherDraft() = withPublicVault {
        val source = graph.secureClipboard.add("", body, grant()).id
        try {
            withPasteSources(vault = true, system = false) { activity ->
                pasteFromVault(activity, decrypt = false)
                Device.onMain {
                    val view = keyboard()
                    assertFalse(body in labels(view))
                    assertTrue("•".repeat(body.length) in labels(view.cipherPanel))
                    view.cipherPanel.onAction(CipherAction.BODY)
                    view.cipherPanel.onAction(CipherAction.REVEAL)
                    assertTrue(body in labels(view.cipherPanel))
                    view.cipherPanel.onAction(CipherAction.CLOSE)
                    view.onCipherRequested(false)
                    view.cipherPanel.onAction(CipherAction.REVEAL)
                    assertFalse(body in texts(view.cipherPanel))
                    assertTrue(activity.editor.text.isEmpty())
                    assertTrue(activity.editorActions.isEmpty())
                }
                assertEquals(1, graph.secureClipboard.count())
            }
        } finally { graph.secureClipboard.remove(source, grant()) }
    }

    @Test fun authenticatedCiphertextCanBeOpenedAndSavedOnlyAfterASeparateConfirmation() = withPublicVault {
        val encoded = publicJwe()
        val original = graph.secureClipboard.add("", encoded, grant()).id
        try {
            withPasteSources(vault = true, system = false) { activity ->
                pasteFromVault(activity, decrypt = true)
                Device.onMain {
                    val view = keyboard()
                    assertTrue(encoded in labels(view.cipherPanel))
                    assertTrue(button(view.cipherPanel.choices, UiR.string.cipher_jwe).isSelected)
                    assertTrue(button(view.cipherPanel, UiR.string.cipher_decrypt).isSelected)
                    assertTrue(activity.editor.text.isEmpty())
                }
                val host = openAuthenticatedSave(activity)
                assertEquals("Authentication alone must not write", 1, graph.secureClipboard.count())
                Device.click(Device.context.getString(R.string.stego_confirm_save))
                Device.await { onMain { host.isFinishing && activity.hasWindowFocus() } }
                val saved = graph.secureClipboard.summaries().single { it.id != original }
                assertTrue(graph.secureClipboard.read(saved.id, grant()) == body)
                assertTrue(graph.secureClipboard.read(original, grant()) == encoded)
                Device.onMain {
                    assertTrue(activity.editor.text.isEmpty())
                    assertTrue(activity.editorActions.isEmpty())
                }
            }
        } finally { graph.secureClipboard.remove(original, grant()) }
    }

    @Test fun leavingAuthenticatedSaveBeforeConfirmationNeitherEnablesTheVaultNorWrites() =
        firstSave(confirm = false)

    @Test fun confirmingTheFirstSaveEnablesTheVaultAndStoresOnlyTheDecryptedText() =
        firstSave(confirm = true)

    private fun firstSave(confirm: Boolean) = withPublicVault {
        withEditor { activity ->
            val encoded = publicJwe()
            Device.onMain {
                val view = keyboard()
                view.onCipherRequested(false)
                view.selectFormat(CipherAction.JWE)
                view.cipherPanel.onAction(CipherAction.DECRYPT)
                view.type(encoded)
            }
            val host = openAuthenticatedSave(activity)
            assertFalse(graph.settings.secureClipboardEnabled)
            assertEquals(0, graph.secureClipboard.count())
            val stale = onMain { button(host.window.decorView, R.string.stego_confirm_save) }
            if (confirm) Device.click(Device.context.getString(R.string.stego_confirm_save))
            else Device.shell("input keyevent KEYCODE_BACK")
            Device.await { onMain { host.isFinishing && activity.hasWindowFocus() } }
            Device.onMain {
                stale.performClick()
                assertTrue(activity.editor.text.isEmpty())
                assertTrue(activity.editorActions.isEmpty())
            }
            Device.instrumentation.waitForIdleSync()
            assertEquals(confirm, graph.settings.secureClipboardEnabled)
            val items = graph.secureClipboard.summaries()
            if (confirm) assertTrue(graph.secureClipboard.read(items.single().id, grant()) == body)
            else assertTrue(items.isEmpty())
        }
    }

    @Test fun pairedVaultCiphertextAndFileCanOnlyDecryptTogetherInTheFreshPanel() = openPairedMessage(false)

    @Test fun pairedMessageSurvivesMoreWhenCipherShortcutIsHidden() {
        val original = graph.settings.keyboardAppearance.toolbar
        try {
            Device.onMain { graph.settings.editKeyboardAppearance {
                copy(toolbar = original.copy(hidden = original.hidden + dev.zeroinput.ime.ui.ToolbarAction.CIPHER))
            } }
            openPairedMessage(true)
        } finally { Device.onMain { graph.settings.editKeyboardAppearance { copy(toolbar = original) } } }
    }

    private fun openPairedMessage(fromMore: Boolean) {
        withPasteSources(vault = true, system = false) { activity ->
            val mode = MessageCredentialMode.KEY_FILE
            val factor = ByteArray(32) { it.toByte() }
            val handoff = graph.stegoHandoff
            try {
                val encoded = MessageCredential(mode, charArrayOf(), factor).use {
                    EnhancedText.seal(body.toCharArray(), it, listOf(MessageStage(MessageCipher.AES)), MessageKdf.NONE)
                }
                Device.onMain {
                    val view = keyboard()
                    val info = requireNotNull(service(view).currentInputEditorInfo)
                    val identity = PasteEditorIdentity(info.packageName, info.fieldId, info.inputType)
                    val request = StegoHandoff.Request(StegoHandoff.Kind.FILE, editor = identity,
                        cipherFile = CipherFileUse(CipherFormat.ENHANCED, mode, decrypt = true))
                    assertTrue(handoff.take(handoff.put(request)) === request)
                    val temporary = encoded.toCharArray()
                    assertTrue(handoff.offerCipherPaste(request, temporary, factor))
                    factor.fill(0)
                    handoff.observePasteEditor(identity)
                    if (fromMore) {
                        fun shortcut(label: Int) = views(view).singleOrNull {
                            it.isShown && it.contentDescription == view.context.getString(label)
                        }
                        assertNull(shortcut(UiR.string.cipher_open))
                        assertTrue(requireNotNull(shortcut(UiR.string.keyboard_tools)).performClick())
                        assertTrue(handoff.hasPaste())
                        assertTrue(requireNotNull(shortcut(UiR.string.cipher_open)).performClick())
                    } else view.onCipherRequested(false)
                    assertTrue(temporary.all { it == '\u0000' })
                    assertTrue(encoded in labels(view.cipherPanel))
                    assertTrue(view.context.getString(UiR.string.cipher_key_file_ready) in labels(view.cipherPanel))
                    assertFalse(handoff.hasPaste() || handoff.hasCipherFile())
                    assertTrue(button(view.cipherPanel, UiR.string.cipher_view).performClick())
                }
                val edit = Device.context.getString(UiR.string.cipher_edit)
                awaitWorker("The paired file was not accepted") { onMain { edit in labels(keyboard().cipherPanel) } }
                Device.onMain {
                    val view = keyboard()
                    assertFalse(body in labels(view))
                    view.cipherPanel.onAction(CipherAction.REVEAL)
                    assertTrue(body in labels(view.cipherPanel))
                    assertTrue(activity.editor.text.isEmpty())
                    assertTrue(activity.editorActions.isEmpty())
                }
            } finally { factor.fill(0); handoff.close() }
        }
    }

    private fun pasteFromVault(activity: InputFixtureActivity, decrypt: Boolean) {
        Device.onMain {
            val view = keyboard()
            view.onCipherRequested(false)
            view.selectFormat(CipherAction.JWE)
            if (decrypt) view.cipherPanel.onAction(CipherAction.DECRYPT)
            assertTrue(button(view.cipherPanel, UiR.string.cipher_paste).performClick())
        }
        val source = Device.context.getString(R.string.stego_paste_vault)
        Device.await { Device.findText(source) != null }
        assertTrue(Device.findText(Device.context.getString(R.string.stego_paste_system)) == null)
        Device.click(source)
        clickStegoVaultEntry(1)
        StegoVaultPlatformTest().authenticate()
        val confirm = Device.context.getString(R.string.stego_confirm_read)
        Device.await { Device.findText(confirm) != null }
        assertFalse(graph.stegoHandoff.hasPaste())
        Device.click(confirm)
        Device.await { onMain { activity.hasWindowFocus() && currentKeyboard() != null } }
        Device.instrumentation.waitForIdleSync()
        Device.onMain {
            val view = keyboard()
            assertTrue(activity.editor.text.isEmpty())
            assertFalse(view.isTextStegoOpen)
            assertTrue(graph.stegoHandoff.hasPaste())
            assertFalse(body in texts(view.cipherPanel))
            view.onCipherRequested(false)
            assertTrue(view.isCipherOpen)
            assertFalse(graph.stegoHandoff.hasPaste())
        }
    }

    private fun openAuthenticatedSave(activity: InputFixtureActivity): StegoSourceActivity {
        Device.onMain {
            val view = keyboard()
            assertFalse(view.context.getString(UiR.string.cipher_save) in labels(view.cipherPanel))
            view.typePassword(password)
            view.cipherPanel.onAction(CipherAction.RUN)
        }
        val save = Device.context.getString(UiR.string.cipher_save)
        awaitWorker("Decryption did not open the local result") { onMain { save in labels(keyboard().cipherPanel) } }
        Device.onMain {
            val view = keyboard()
            assertFalse(body in labels(view))
            assertTrue(button(view.cipherPanel, UiR.string.cipher_save).performClick())
            assertTrue(activity.editor.text.isEmpty())
        }
        Device.click(Device.context.getString(UiR.string.stego_save))
        if (!graph.settings.secureClipboardEnabled) {
            val next = Device.context.getString(R.string.clipboard_guide_continue)
            Device.await { Device.findText(next)?.let { it.isEnabled && it.window?.isFocused == true } == true }
            Device.click(next)
            Device.await { Device.findText(next) == null }
        }
        StegoVaultPlatformTest().authenticate()
        val confirm = Device.context.getString(R.string.stego_confirm_save)
        Device.await { Device.findText(confirm) != null }
        return onMain {
            val host = requireNotNull(resumedSource())
            assertTrue(host.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertFalse(texts(host.window.decorView).any { body in it || password in it })
            assertTrue(activity.editor.text.isEmpty())
            host
        }
    }

    private fun resumedSource() = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<StegoSourceActivity>().singleOrNull()

    private fun publicJwe() = MessageCredential(MessageCredentialMode.PASSPHRASE, password.toCharArray()).use {
        JweText.seal(body.toCharArray(), it)
    }

    private fun grant() = AuthenticationGrant.afterSuccessfulSystemAuthentication()

    private fun withPublicVault(run: () -> Unit) {
        assumeTrue("Requires an isolated emulator with the public PIN",
            InstrumentationRegistry.getArguments().getString("stegoTestPin") == "2468")
        assumeTrue(graph.secureClipboard.count() == 0)
        try { run() } finally {
            Device.onMain { resumedSource()?.finish(); graph.stegoHandoff.close() }
            val vault = graph.secureClipboard
            for (item in vault.summaries()) {
                if (vault.read(item.id, grant()) == body) vault.remove(item.id, grant())
            }
        }
    }

    private fun withPasteSources(vault: Boolean, system: Boolean, run: (InputFixtureActivity) -> Unit) {
        val previous = graph.settings.stegoDefaults
        try {
            Device.onMain { graph.settings.stegoDefaults = previous.copy(vaultPaste = vault, systemPaste = system) }
            withEditor(vaultEnabled = true, action = run)
        } finally { Device.onMain { graph.settings.stegoDefaults = previous } }
    }

    @Test fun physicalPressDismissesCipherChoicesWithoutEditingTheBody() = checkDialogPress(
        UiR.string.cipher_body_hint, R.string.stego_credential_mode,
    ) {
        onCipherRequested(false)
        type("1")
        cipherPanel.onAction(CipherAction.CREDENTIAL_MODE)
    }

    @Test fun physicalPressDismissesStegoClearWithoutEditingTheSecret() = checkDialogPress(
        UiR.string.stego_secret_hint, R.string.stego_clear_field_warning,
    ) {
        onTextStegoRequested()
        textStegoPanel.onAction(StegoAction.SECRET)
        type("1")
        textStegoPanel.onAction(StegoAction.CLEAR_FIELD)
    }

    private fun checkDialogPress(hint: Int, dialogLabel: Int, open: ZeroInputView.() -> Unit) = withEditor { activity ->
        fun length() = views(keyboard()).filterIsInstance<TextView>()
            .single { it.hint == it.context.getString(hint) }.length()
        fun press() {
            val ime = service(keyboard())
            val now = SystemClock.uptimeMillis()
            val code = KeyEvent.KEYCODE_2
            val key = KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0)
            assertTrue(ime.onKeyDown(code, key))
            assertTrue(ime.onKeyDown(code, KeyEvent.changeTimeRepeat(key, SystemClock.uptimeMillis(), 1)))
            assertTrue(ime.onKeyUp(code, KeyEvent.changeAction(key, KeyEvent.ACTION_UP)))
        }
        Device.onMain { keyboard().open() }
        val label = Device.context.getString(dialogLabel)
        Device.await { Device.findText(label) != null }
        Device.onMain {
            assertEquals(1, length())
            press()
            assertEquals(1, length())
        }
        Device.instrumentation.waitForIdleSync()
        assertNull(Device.findText(label))
        Device.onMain {
            press()
            assertEquals(3, length())
            assertTrue(activity.editor.text.isEmpty())
        }
    }

    @Test fun heldKeyCannotRepeatIntoTheCredentialFieldOrResumeOnReturn() = withEditor { activity ->
        Device.onMain {
            val view = keyboard()
            view.onCipherRequested(false)
            val ime = service(view)
            val now = SystemClock.uptimeMillis()
            val code = KeyEvent.KEYCODE_1
            val key = KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0)
            fun size(hint: Int) = views(view.cipherPanel).filterIsInstance<TextView>()
                .single { it.hint == view.context.getString(hint) }.length()
            assertTrue(ime.onKeyDown(code, key))
            assertEquals(1, size(UiR.string.cipher_body_hint))
            view.cipherPanel.onAction(CipherAction.CREDENTIAL)
            assertTrue(ime.onKeyDown(code, KeyEvent.changeTimeRepeat(key, SystemClock.uptimeMillis(), 1)))
            assertEquals(0, size(UiR.string.cipher_credential_hint))
            view.cipherPanel.onAction(CipherAction.BODY)
            assertTrue(ime.onKeyDown(code, KeyEvent.changeTimeRepeat(key, SystemClock.uptimeMillis(), 2)))
            assertTrue(ime.onKeyUp(code, KeyEvent.changeAction(key, KeyEvent.ACTION_UP)))
            assertEquals(1, size(UiR.string.cipher_body_hint))
            assertTrue(activity.editor.text.isEmpty())
        }
    }

    @Test fun returnedKeyFileOpensOnlyOnceOnExplicitToolbarTap() = fileRoundTrip(CipherFormat.ENHANCED)

    @Test fun xianyuFileAndPasswordRemainBoundToTheSameOperation() = fileRoundTrip(CipherFormat.XIANYU)

    private fun fileRoundTrip(format: CipherFormat) = withEditor { activity ->
        val mode = if (format == CipherFormat.ENHANCED) MessageCredentialMode.KEY_FILE else MessageCredentialMode.PASSPHRASE_FILE
        val publicFactor = ByteArray(32) { it.toByte() }
        try {
            Device.onMain {
                val view = keyboard()
                val info = requireNotNull(service(view).currentInputEditorInfo)
                val identity = PasteEditorIdentity(info.packageName, info.fieldId, info.inputType)
                val request = StegoHandoff.Request(StegoHandoff.Kind.FILE, editor = identity,
                    cipherFile = CipherFileUse(format, mode, decrypt = false))
                val handoff = graph.stegoHandoff
                assertTrue(handoff.take(handoff.put(request)) === request)
                assertTrue(handoff.offerFile(request, publicFactor))
                handoff.observePasteEditor(identity)
                assertTrue(activity.editor.text.isEmpty())
                val shortcut = views(view).single {
                    it.isShown && it.contentDescription == view.context.getString(UiR.string.cipher_open)
                }
                assertTrue(shortcut.performClick())
                assertTrue(view.isCipherOpen)
                assertTrue(view.context.getString(UiR.string.cipher_key_file_ready) in labels(view.cipherPanel))
                assertFalse(handoff.hasCipherFile())
                view.type(body)
                if (mode.password) view.typePassword(password)
                assertTrue(button(view.cipherPanel, UiR.string.cipher_run).performClick())
            }
            awaitWorker("Key file submission did not finish") { onMain { activity.editor.text.isNotEmpty() } }
            val encoded = onMain { activity.editor.text.toString() }
            val opened = if (format == CipherFormat.ENHANCED) {
                MessageCredential(mode, charArrayOf(), publicFactor).use { EnhancedText.open(encoded, it, MessageKdf.NONE) }
            } else XianyuText.open(encoded, password.toCharArray(), MessageKdf.STANDARD, publicFactor)
            try { assertTrue(opened.contentEquals(body.toCharArray())) } finally { opened.fill('\u0000') }
            Device.onMain {
                val view = keyboard()
                view.onCipherRequested(false)
                assertFalse(view.context.getString(UiR.string.cipher_key_file_ready) in labels(view.cipherPanel))
                assertTrue(activity.editorActions.isEmpty())
            }
        } finally { publicFactor.fill(0); graph.stegoHandoff.close() }
    }

    private fun roundTrip(format: CipherAction, passphrase: String = password) = withEditor { activity ->
        var changes = 0
        Device.onMain {
            activity.editor.doAfterTextChanged { changes++ }
            val view = keyboard()
            view.onCipherRequested(false)
            assertTrue(view.isCipherOpen)
            val flags = requireNotNull(service(view).window?.window).attributes.flags
            assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            view.selectFormat(format)
            if (format == CipherAction.JWE) {
                assertTrue(view.context.getString(UiR.string.cipher_warning) in labels(view.cipherPanel))
            }
            view.type(body)
            view.typePassword(passphrase)
            assertFalse(labels(view).any { body in it || it == passphrase })
            assertTrue(activity.editor.text.isEmpty())
            assertEquals(0, changes)
            repeat(2) { view.cipherPanel.onAction(CipherAction.RUN) }
        }
        awaitWorker("Ciphertext was not committed") { onMain { activity.editor.text.isNotEmpty() } }
        val encoded = onMain {
            assertEquals(1, changes)
            assertTrue(activity.editorActions.isEmpty())
            assertFalse(keyboard().isCipherOpen)
            activity.editor.text.toString()
        }
        assertFalse(body in encoded || passphrase in encoded)
        when (format) {
            CipherAction.ENHANCED -> assertTrue(encoded.startsWith("ZIE1."))
            CipherAction.JWE -> assertEquals(4, encoded.count { it == '.' })
            CipherAction.XIANYU -> assertTrue(encoded.startsWith("Q1ZURU5DMDE"))
            else -> error("Unexpected test format")
        }
        selectForImport(activity, encoded.length)
        Device.onMain {
            val view = keyboard()
            view.onCipherRequested(false)
            assertTrue(view.isCipherOpen)
            view.selectFormat(format)
            view.cipherPanel.onAction(CipherAction.DECRYPT)
            view.cipherPanel.onAction(CipherAction.SELECTION)
        }
        Device.await("The selected envelope did not reach the local draft") {
            onMain { encoded in labels(keyboard().cipherPanel) }
        }
        Device.onMain {
            val view = keyboard()
            view.typePassword(passphrase)
            view.cipherPanel.onAction(CipherAction.RUN)
        }
        val edit = Device.context.getString(UiR.string.cipher_edit)
        awaitWorker("The local result was not ready") { onMain { edit in labels(keyboard().cipherPanel) } }
        Device.onMain {
            val view = keyboard()
            assertTrue("•".repeat(body.length) in labels(view.cipherPanel))
            assertFalse(body in labels(view))
            view.cipherPanel.onAction(CipherAction.REVEAL)
            assertTrue(body in labels(view.cipherPanel))
            view.cipherPanel.onAction(CipherAction.CLOSE)
            assertFalse(view.isCipherOpen)
            assertFalse(texts(view.cipherPanel).any { body in it || encoded in it || it == passphrase })
            assertTrue(activity.editor.text.toString() == encoded)
            assertTrue(activity.editorActions.isEmpty())
            assertEquals(1, changes)
            assertFalse(graph.settings.secureClipboardEnabled)
            assertFalse(graph.settings.privateDraftEnabled)
        }
    }

    @Test fun privateTransferPreservesMaskAndSkipsTheConfiguredVaultCopy() = withEditor(privateDraft = true) { activity ->
        val count = graph.secureClipboard.count()
        Device.onMain {
            val view = keyboard()
            view.type(body)
            view.onCipherRequested(true)
            assertTrue(view.isCipherOpen)
            assertFalse(view.isPrivateDraftOpen)
            assertFalse(body in labels(view))
            val options = button(view.cipherPanel, UiR.string.cipher_options)
            assertTrue(options.isSelected)
            assertTrue(view.context.getString(UiR.string.cipher_algorithms) in labels(view.cipherPanel))
            assertTrue(options.performClick())
            assertFalse(options.isSelected)
            assertFalse(view.context.getString(UiR.string.cipher_algorithms) in labels(view.cipherPanel))
            view.cipherPanel.onAction(CipherAction.BODY)
            view.cipherPanel.onAction(CipherAction.REVEAL)
            assertTrue(body in labels(view.cipherPanel))
            assertTrue(activity.editor.text.isEmpty())
            view.typePassword(password)
            view.cipherPanel.onAction(CipherAction.RUN)
        }
        awaitWorker("Transferred draft was not encrypted") { onMain { activity.editor.text.isNotEmpty() } }
        Device.onMain {
            assertTrue(activity.editor.text.startsWith("ZIE1."))
            assertFalse(body in activity.editor.text)
            assertTrue(activity.editorActions.isEmpty())
            assertTrue(graph.settings.privateDraftEnabled)
            assertTrue(graph.settings.savePrivateDraftOnSubmit)
        }
        assertEquals(count, graph.secureClipboard.count())
    }

    @Test fun transferOverTheUtf8BudgetKeepsTheEntirePrivateDraft() = withEditor(privateDraft = true) { activity ->
        val oversized = "文".repeat(MessageLimits.SECRET_BYTES / 3 + 1)
        Device.onMain {
            val view = keyboard()
            view.type(oversized)
            view.onCipherRequested(true)
            assertTrue(view.isPrivateDraftOpen)
            assertFalse(view.isCipherOpen)
            view.onPrivateDraftPreview()
            assertTrue(oversized in labels(view))
            assertTrue(activity.editor.text.isEmpty())
        }
    }

    @Test fun closingAndReopeningRevokesTheWorkerAndThePreviousPanelActions() = withEditor { activity ->
        val worker = StegoCryptoWorker.executor
        val done = worker.completedTaskCount
        Device.onMain {
            val view = keyboard()
            view.onCipherRequested(false)
            view.type(body)
            view.typePassword(password)
            val stale = view.cipherPanel.onAction
            stale(CipherAction.RUN)
            assertTrue(view.context.getString(UiR.string.stego_working) in labels(view.cipherPanel))
            view.closeAuxiliaryInput()
            view.onCipherRequested(false)
            assertTrue(view.isCipherOpen)
            stale(CipherAction.CLOSE)
            assertTrue(view.isCipherOpen)
        }
        awaitWorker("The revoked crypto operation did not drain") { worker.completedTaskCount > done }
        Device.instrumentation.waitForIdleSync()
        Device.onMain {
            val view = keyboard()
            assertTrue(view.isCipherOpen)
            assertTrue(activity.editor.text.isEmpty())
            assertTrue(activity.editorActions.isEmpty())
            assertFalse(labels(view.cipherPanel).any { body in it || it == password || it.startsWith("•") })
        }
    }

    @Test fun movingTheTargetSelectionRevokesThePendingEncryptedReplacement() = withEditor { activity ->
        val untouched = "public selection"
        Device.onMain { activity.editor.setText(untouched) }
        selectForImport(activity, untouched.length)
        val worker = StegoCryptoWorker.executor
        val done = worker.completedTaskCount
        Device.onMain {
            val view = keyboard()
            view.onCipherRequested(false)
            view.type(body)
            view.typePassword(password)
            view.cipherPanel.onAction(CipherAction.RUN)
            assertTrue(view.context.getString(UiR.string.stego_working) in labels(view.cipherPanel))
            activity.editor.setSelection(0)
        }
        Device.await("Selection move did not revoke the operation") { onMain { !keyboard().isCipherOpen } }
        awaitWorker("The cancelled worker did not drain") { worker.completedTaskCount > done }
        Device.instrumentation.waitForIdleSync()
        Device.onMain {
            assertTrue(activity.editor.text.toString() == untouched)
            assertTrue(activity.editorActions.isEmpty())
        }
    }

    @Test fun aWrongJwePasswordNeverOpensAResultOrChangesTheHost() = withEditor { activity ->
        val encoded = publicJwe()
        val worker = StegoCryptoWorker.executor
        val done = worker.completedTaskCount
        Device.onMain {
            val view = keyboard()
            view.onCipherRequested(false)
            view.cipherPanel.onAction(CipherAction.JWE)
            view.cipherPanel.onAction(CipherAction.DECRYPT)
            view.type(encoded)
            view.typePassword("public rejected fixture")
            view.cipherPanel.onAction(CipherAction.RUN)
        }
        awaitWorker("The invalid credential was not processed") { worker.completedTaskCount > done }
        Device.instrumentation.waitForIdleSync()
        Device.onMain {
            val view = keyboard()
            assertTrue(view.isCipherOpen)
            assertFalse(view.context.getString(UiR.string.cipher_edit) in labels(view.cipherPanel))
            assertFalse(body in texts(view))
            assertTrue(activity.editor.text.isEmpty())
            assertTrue(activity.editorActions.isEmpty())
        }
    }

    @Test fun passwordEditorRefusesBothEntries() =
        withEditor(type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, action = ::assertDenied)

    @Test fun editorOptOutRefusesBothEntries() =
        withEditor(flags = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, action = ::assertDenied)

    private fun assertDenied(activity: InputFixtureActivity) = Device.onMain {
        val view = keyboard()
        for (fromDraft in listOf(false, true)) {
            view.onCipherRequested(fromDraft)
            assertFalse(view.isCipherOpen)
            assertFalse(view.isPrivateDraftOpen)
        }
        assertTrue(activity.editor.text.isEmpty())
        assertFalse(graph.settings.secureClipboardEnabled)
    }

    private fun selectForImport(activity: InputFixtureActivity, length: Int) {
        // The new binding must own the selected range before the IME requests it.
        Device.onMain {
            activity.editor.selectAll()
            activity.getSystemService(InputMethodManager::class.java).restartInput(activity.editor)
        }
        Device.await("The IME did not bind the selected range") {
            onMain {
                currentKeyboard()?.let { service(it).currentInputEditorInfo }?.let {
                    it.initialSelStart == 0 && it.initialSelEnd == length
                } == true
            }
        }
        Device.instrumentation.waitForIdleSync()
    }

    private fun withEditor(
        type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
        flags: Int = 0,
        privateDraft: Boolean = false,
        vaultEnabled: Boolean = privateDraft,
        action: (InputFixtureActivity) -> Unit,
    ) {
        val settings = graph.settings
        val previousDraft = settings.privateDraftEnabled
        val previousCopy = settings.savePrivateDraftOnSubmit
        val previousVault = settings.secureClipboardEnabled
        val previousIncognito = settings.incognitoMode
        val method = "${Device.context.packageName}/dev.zeroinput.ime.ZeroInputService"
        val original = Device.shell("settings get secure default_input_method").trim()
        val enabled = Device.shell("ime list -s").lineSequence().any { it.trim() == method }
        var fixture: InputFixtureActivity? = null
        try {
            Device.onMain {
                settings.incognitoMode = false
                setPrivateDefault(privateDraft)
                settings.secureClipboardEnabled = vaultEnabled
                settings.savePrivateDraftOnSubmit = true
            }
            if (!enabled) Device.shell("ime enable $method")
            if (original != method) Device.shell("ime set $method")
            val activity = Device.instrumentation.startActivitySync(Intent(Device.context, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("ordinary_fixture", true)
                .putExtra("input_type", type).putExtra("ime_options", flags)) as InputFixtureActivity
            fixture = activity
            Device.showFixtureKeyboard(activity)
            if (privateDraft) Device.await { onMain { currentKeyboard()?.isPrivateDraftOpen == true } }
            action(activity)
        } finally {
            Device.onMain {
                fixture?.finish()
                setPrivateDefault(previousDraft)
                settings.secureClipboardEnabled = previousVault
                settings.savePrivateDraftOnSubmit = previousCopy
                settings.incognitoMode = previousIncognito
            }
            if (original != method && original.isNotBlank() && original != "null") Device.shell("ime set $original")
            if (!enabled) Device.shell("ime disable $method")
        }
    }

    private fun setPrivateDefault(enabled: Boolean) {
        if (graph.settings.privateDraftEnabled != enabled) {
            assertTrue(graph.settings.setPrivateDraftEnabled(enabled, AuthenticationGrant.afterSuccessfulSystemAuthentication()))
        }
    }

    private fun ZeroInputView.type(value: String) = dispatchKeyboardAction(KeyboardAction.LiteralText(value))

    private fun ZeroInputView.selectFormat(action: CipherAction) {
        val choice = button(cipherPanel.choices, when (action) {
            CipherAction.ENHANCED -> UiR.string.cipher_enhanced
            CipherAction.JWE -> UiR.string.cipher_jwe
            CipherAction.XIANYU -> UiR.string.cipher_xianyu
            else -> error("Expected a format selector")
        })
        assertTrue(choice.isEnabled && choice.performClick())
        assertTrue(choice.isSelected)
    }

    private fun button(root: View, label: Int) = views(root).filterIsInstance<TextView>().single {
        it.isShown && it.text.toString() == it.context.getString(label)
    }

    private fun ZeroInputView.typePassword(value: String) {
        cipherPanel.onAction(CipherAction.CREDENTIAL)
        type(value)
    }

    private fun service(view: ZeroInputView): ZeroInputService {
        var context = view.context
        while (context is ContextWrapper && context !is ZeroInputService) context = context.baseContext
        return context as ZeroInputService
    }

    private fun currentKeyboard() = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::views)
        .filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }

    private fun keyboard() = requireNotNull(currentKeyboard())

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) repeat(root.childCount) { yieldAll(views(root.getChildAt(it))) }
    }

    private fun texts(root: View, visible: Boolean = false) = views(root).filterIsInstance<TextView>()
        .filter { !visible || it.isShown }.map { it.text.toString() }

    private fun labels(root: View) = texts(root, visible = true)

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        Device.onMain { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun awaitWorker(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 45_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
        assertTrue(message, condition())
    }
}
