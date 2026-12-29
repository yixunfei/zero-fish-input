package dev.zeroinput.ime.textstego

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import dev.zeroinput.ime.clipboard.PasteEditorIdentity
import dev.zeroinput.ime.settings.SettingsRepository
import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.ime.ui.StegoField
import dev.zeroinput.security.message.MessageCredentialMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StegoHandoffTest {
    private val fixtureEditor = PasteEditorIdentity("public.fixture", 1, 1)
    private val xianyu = CipherFileUse(CipherFormat.XIANYU, MessageCredentialMode.PASSPHRASE_FILE, decrypt = true)
    private val bodyUse = CipherPasteUse(CipherFormat.JWE, MessageCredentialMode.PASSPHRASE, decrypt = false)

    private fun StegoHandoff.pasteRequest(use: CipherPasteUse = bodyUse): StegoHandoff.Request {
        val request = StegoHandoff.Request(StegoHandoff.Kind.VAULT, editor = fixtureEditor, target = use.target,
            cipherPaste = use)
        return requireNotNull(take(put(request)))
    }

    @Test fun directPasteIsSingleUseAndCannotReachAnotherPanelOrReplaceANewerRequest() {
        val context: Context = RuntimeEnvironment.getApplication()
        val handoff = StegoHandoff(context, SettingsRepository(context)) { 1L }
        try {
            for (use in listOf(bodyUse, bodyUse.copy(decrypt = true))) {
                val stale = handoff.pasteRequest(use)
                val fresh = handoff.pasteRequest(use)
                val previous = "previous".toCharArray()
                assertFalse(handoff.offerCipherPaste(stale, previous))
                assertTrue(previous.all { it == '\u0000' })
                val bytes = " public \r\n".toCharArray()
                assertTrue(handoff.offerCipherPaste(fresh, bytes))
                assertFalse(handoff.offerCipherPaste(fresh, "duplicate".toCharArray()))
                assertTrue(handoff.hasPaste())
                requireNotNull(handoff.takeCipherPaste(fixtureEditor)).use {
                    assertEquals(use, it.cipherPaste)
                    assertEquals(if (use.decrypt) StegoField.CARRIER else StegoField.SECRET, it.target)
                    assertNull(it.pairedFile)
                    assertSame(bytes, it.text)
                }
                assertTrue(bytes.all { it == '\u0000' })
                assertNull(handoff.takeCipherPaste(fixtureEditor))
            }
            val wrongPanel = "public".toCharArray()
            assertTrue(handoff.offerCipherPaste(handoff.pasteRequest(), wrongPanel))
            assertNull(handoff.takePaste(fixtureEditor))
            assertTrue(wrongPanel.all { it == '\u0000' })
            val stego = "public".toCharArray()
            assertTrue(handoff.offerPaste(stego, fixtureEditor, StegoField.SECRET, 1L))
            assertNull(handoff.takeCipherPaste(fixtureEditor))
            assertTrue(stego.all { it == '\u0000' })
        } finally { handoff.destroy() }
    }

    @Test fun directPasteRejectsInvalidTargetsCredentialsAndUnapprovedFileFactors() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        val handoff = StegoHandoff(context, settings) { 1L }
        try {
            for (field in StegoField.entries.filterNot { it == StegoField.SECRET }) {
                val request = StegoHandoff.Request(StegoHandoff.Kind.VAULT, editor = fixtureEditor, target = field,
                    cipherPaste = bodyUse)
                assertNull(handoff.take(handoff.put(request)))
            }
            for (mode in listOf(MessageCredentialMode.KEY_FILE, MessageCredentialMode.LOCAL_BIOMETRIC_PASSWORD)) {
                val request = StegoHandoff.Request(StegoHandoff.Kind.VAULT, editor = fixtureEditor, target = StegoField.SECRET,
                    cipherPaste = bodyUse.copy(mode = mode))
                assertNull(handoff.take(handoff.put(request)))
            }
            val over = CharArray(700) { '字' }
            assertFalse(handoff.offerCipherPaste(handoff.pasteRequest(), over))
            assertTrue(over.all { it == '\u0000' })
            assertFalse(handoff.offerCipherPaste(handoff.pasteRequest(), "test".toCharArray(), ByteArray(32)))
            assertFalse(handoff.offerCipherPaste(handoff.fileRequest(), "test".toCharArray()))
            assertFalse(handoff.offerCipherPaste(handoff.fileRequest(), "test".toCharArray(), ByteArray(31)))
            assertFalse(handoff.offerCipherPaste(handoff.fileRequest(null), "test".toCharArray(), ByteArray(32)))
            val denied = handoff.pasteRequest()
            settings.stegoDefaults = settings.stegoDefaults.copy(vaultPaste = false)
            assertFalse(handoff.offerCipherPaste(denied, "test".toCharArray()))
            assertNull(handoff.take(handoff.put(denied)))
        } finally { handoff.destroy() }
    }

    @Test fun pairedFileAndVaultSelectionArriveTogetherOrExpireTogether() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        var generation = 1L
        val handoff = StegoHandoff(context, settings) { generation }
        val factor = ByteArray(32) { it.toByte() }
        try {
            val value = "public fixture".toCharArray()
            val source = handoff.fileRequest()
            assertTrue(handoff.offerCipherPaste(source, value, factor))
            assertFalse(handoff.offerFile(source, factor))
            assertTrue(handoff.hasPaste())
            assertNull(handoff.takeCipherFile(fixtureEditor))
            val paste = requireNotNull(handoff.takeCipherPaste(fixtureEditor))
            val file = requireNotNull(paste.pairedFile)
            assertEquals(xianyu, file.cipherFile)
            assertEquals(xianyu.pasteUse(), paste.cipherPaste)
            assertArrayEquals(factor, file.factor)
            assertNotSame(factor, file.factor)
            paste.close()
            assertTrue(value.all { it == '\u0000' } && file.factor.all { it.toInt() == 0 })
            assertNull(handoff.takeCipherPaste(fixtureEditor))
            val revoke = listOf<() -> Unit>(
                { generation++ },
                { settings.incognitoMode = !settings.incognitoMode },
                { shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS) },
                { context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF)); shadowOf(Looper.getMainLooper()).idle() },
                { handoff.observePasteEditor(fixtureEditor); handoff.leavePasteEditor() },
                { assertNull(handoff.takeCipherPaste(fixtureEditor.copy(fieldId = 2))) },
                { assertNull(handoff.takeFile(fixtureEditor)) },
                { handoff.cancelPaste() },
            )
            for (cancel in revoke) {
                val pending = "public fixture".toCharArray()
                assertTrue(handoff.offerCipherPaste(handoff.fileRequest(), pending, factor))
                cancel()
                assertNull(handoff.takeCipherPaste(fixtureEditor))
                assertNull(handoff.takeCipherFile(fixtureEditor))
                assertTrue(pending.all { it == '\u0000' })
            }
            val revoked = handoff.fileRequest()
            generation++
            assertFalse(handoff.offerCipherPaste(revoked, "public".toCharArray(), factor))
        } finally { handoff.destroy() }
    }

    @Test fun resultDeadlineSurvivesLaunchAndAnExpiredSaveCannotBeClaimed() {
        val context: Context = RuntimeEnvironment.getApplication()
        val handoff = StegoHandoff(context, SettingsRepository(context)) { 1L }
        fun save(chars: CharArray, remaining: Long) = StegoHandoff.Request(StegoHandoff.Kind.SAVE, chars,
            cipherSaveDeadline = SystemClock.elapsedRealtime() + remaining)
        try {
            for (remaining in listOf(0L, 60_000L)) {
                val chars = "fixture".toCharArray()
                assertNull(handoff.take(handoff.put(save(chars, remaining))))
                assertTrue(chars.all { it == '\u0000' })
            }
            val expiring = "fixture".toCharArray()
            val request = requireNotNull(handoff.take(handoff.put(save(expiring, 500L))))
            shadowOf(Looper.getMainLooper()).idleFor(501L, TimeUnit.MILLISECONDS)
            assertTrue(expiring.all { it == '\u0000' })
            assertNull(request.takeAddition())
            val valid = "fixture".toCharArray()
            val fresh = requireNotNull(handoff.take(handoff.put(save(valid, 1000L))))
            requireNotNull(fresh.takeAddition()).use { pending ->
                pending.consume { assertSame(valid, it) }
            }
            assertNull(fresh.takeAddition())
            assertTrue(valid.all { it == '\u0000' })
        } finally { handoff.destroy() }
    }

    @Test fun confirmedFirstSaveCanOnlyEnableItsOwnRequestAndNewWorkRevokesIt() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        settings.secureClipboardEnabled = false
        val handoff = StegoHandoff(context, settings) { 1L }
        val chars = "public fixture".toCharArray()
        try {
            val save = StegoHandoff.Request(StegoHandoff.Kind.SAVE, chars,
                cipherSaveDeadline = SystemClock.elapsedRealtime() + 25_000L)
            assertSame(save, handoff.take(handoff.put(save)))
            assertFalse(handoff.enableForConfirmedSave(save))
            assertFalse(settings.secureClipboardEnabled)
            requireNotNull(save.takeAddition()).use {
                assertTrue(handoff.enableForConfirmedSave(save))
                assertTrue(settings.secureClipboardEnabled)
                assertTrue(handoff.ownsSource(save))
                val newer = handoff.pasteRequest()
                assertFalse(handoff.ownsSource(save))
                handoff.cancelSource(save)
                assertTrue(handoff.ownsSource(newer))
            }
            assertTrue(chars.all { it == '\u0000' })
        } finally { handoff.destroy() }
    }

    private fun StegoHandoff.fileRequest(use: CipherFileUse? = xianyu): StegoHandoff.Request {
        val request = StegoHandoff.Request(StegoHandoff.Kind.FILE, editor = fixtureEditor, cipherFile = use)
        return requireNotNull(take(put(request)))
    }

    @Test fun keyFileIsBoundToOneWorkflowAndCarriesFormatDirectionAndModeOnlyOnce() {
        val context: Context = RuntimeEnvironment.getApplication()
        val handoff = StegoHandoff(context, SettingsRepository(context)) { 1L }
        val fixture = ByteArray(32) { it.toByte() }
        try {
            val enhanced = CipherFileUse(CipherFormat.ENHANCED, MessageCredentialMode.RANDOM_KEY_FILE, false)
            for (use in listOf(xianyu, enhanced)) {
                assertTrue(handoff.offerFile(handoff.fileRequest(use), fixture))
                assertTrue(handoff.hasCipherFile())
                handoff.observePasteEditor(fixtureEditor)
                val accepted = requireNotNull(handoff.takeCipherFile(fixtureEditor))
                accepted.use {
                    assertEquals(use, it.cipherFile)
                    assertNull(it.use)
                    assertArrayEquals(fixture, it.factor)
                    assertNotSame(fixture, it.factor)
                }
                assertTrue(accepted.factor.all { it.toInt() == 0 })
                assertNull(handoff.takeCipherFile(fixtureEditor))
                assertFalse(handoff.hasCipherFile())
            }
            assertTrue(handoff.offerFile(handoff.fileRequest(null), fixture))
            assertNull(handoff.takeCipherFile(fixtureEditor))
            assertNull(handoff.takeFile(fixtureEditor))
            assertTrue(handoff.offerFile(handoff.fileRequest(), fixture))
            assertNull(handoff.takeFile(fixtureEditor))
            assertNull(handoff.takeCipherFile(fixtureEditor))
            assertTrue(handoff.offerFile(handoff.fileRequest(null), fixture))
            requireNotNull(handoff.takeFile(fixtureEditor)).use { assertNull(it.cipherFile) }
            val paste = "public.fixture".toCharArray()
            assertTrue(handoff.offerPaste(paste, fixtureEditor, dev.zeroinput.ime.ui.StegoField.SECRET, 1L))
            assertNull(handoff.takeCipherFile(fixtureEditor))
            assertFalse(handoff.hasPaste())
            assertTrue(paste.all { it == '\u0000' })
        } finally { handoff.destroy() }
    }

    @Test fun pendingKeyFileRefusesMismatchedFormatsAndLateCompletions() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        var generation = 1L
        val handoff = StegoHandoff(context, settings) { generation }
        val fixture = ByteArray(32)
        try {
            for (bad in listOf(xianyu.copy(format = CipherFormat.JWE),
                    xianyu.copy(mode = MessageCredentialMode.RANDOM_KEY_FILE), xianyu.copy(mode = MessageCredentialMode.PASSPHRASE))) {
                assertNull(handoff.take(handoff.put(StegoHandoff.Request(StegoHandoff.Kind.FILE,
                    editor = fixtureEditor, cipherFile = bad))))
            }
            val malformed = "public.fixture".toCharArray()
            assertNull(handoff.take(handoff.put(StegoHandoff.Request(StegoHandoff.Kind.SAVE,
                text = malformed, editor = fixtureEditor, cipherFile = xianyu))))
            assertTrue(malformed.all { it == '\u0000' })
            val old = handoff.fileRequest()
            val fresh = handoff.fileRequest()
            assertFalse(handoff.offerFile(old, fixture))
            assertTrue(handoff.offerFile(fresh, fixture))
            assertFalse(handoff.offerFile(fresh, fixture))
            requireNotNull(handoff.takeCipherFile(fixtureEditor)).close()
            val revoked = handoff.fileRequest()
            generation++
            assertFalse(handoff.offerFile(revoked, fixture))
            val cancelled = handoff.fileRequest()
            settings.incognitoMode = !settings.incognitoMode
            assertFalse(handoff.offerFile(cancelled, fixture))
            assertFalse(handoff.offerFile(handoff.fileRequest(), ByteArray(31)))
            assertNull(handoff.takeCipherFile(fixtureEditor))
        } finally { handoff.destroy() }
    }

    @Test fun cipherFileReturnExpiresAndIsRevokedOnEditorSettingsScreenAndDeletionChanges() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        var generation = 1L
        val handoff = StegoHandoff(context, settings) { generation }
        val wrong = fixtureEditor.copy(fieldId = 2)
        try {
            val revoke = listOf<() -> Unit>(
                { generation++ },
                { settings.incognitoMode = !settings.incognitoMode },
                { shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS) },
                { context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF)); shadowOf(Looper.getMainLooper()).idle() },
                { assertNull(handoff.takeCipherFile(wrong)) },
                { handoff.observePasteEditor(wrong) },
                { handoff.observePasteEditor(fixtureEditor); handoff.leavePasteEditor() },
                { handoff.cancelPaste() },
            )
            for (action in revoke) {
                assertTrue(handoff.offerFile(handoff.fileRequest(), ByteArray(32)))
                assertTrue(handoff.hasCipherFile())
                action()
                assertNull(handoff.takeCipherFile(fixtureEditor))
                assertFalse(handoff.hasCipherFile())
            }
        } finally { handoff.destroy() }
    }

    @Test fun authenticatedWordingPastePreservesTheExplicitModeForOneEditorBoundDelivery() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        val handoff = StegoHandoff(context, settings) { 1L }
        val editor = dev.zeroinput.ime.clipboard.PasteEditorIdentity("public.fixture", 1, 1)
        val verse = "江水浸云光，山径通幽处。".toCharArray()
        try {
            assertTrue(handoff.offerPaste(verse, editor, dev.zeroinput.ime.ui.StegoField.CARRIER, 1L,
                wording = StegoWordingProfile.SEVEN_VERSE))
            requireNotNull(handoff.takePaste(editor)).use { received ->
                assertEquals(StegoWordingProfile.SEVEN_VERSE, received.wording)
                assertSame(verse, received.text)
            }
            assertTrue(verse.all { it == '\u0000' })
            assertNull(handoff.takePaste(editor))
        } finally { handoff.destroy() }
    }

    @Test fun secretPasteIsOneUseAndRejectsDisabledPasteOversizeAndCredentialTargets() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        val original = settings.stegoDefaults
        val handoff = StegoHandoff(context, settings) { 1L }
        val editor = dev.zeroinput.ime.clipboard.PasteEditorIdentity("public.fixture", 1, 1)
        try {
            settings.stegoDefaults = original.copy(vaultPaste = true)
            val text = "public secret fixture".toCharArray()
            assertTrue(handoff.offerPaste(text, editor, dev.zeroinput.ime.ui.StegoField.SECRET, expectedGeneration = 1L))
            val accepted = requireNotNull(handoff.takePaste(editor))
            assertEquals(dev.zeroinput.ime.ui.StegoField.SECRET, accepted.target)
            accepted.close(); assertTrue(text.all { it == '\u0000' })
            for (field in listOf(dev.zeroinput.ime.ui.StegoField.CREDENTIAL, dev.zeroinput.ime.ui.StegoField.KEY_BITS)) {
                val rejected = "public denied".toCharArray()
                assertFalse(handoff.offerPaste(rejected, editor, field, expectedGeneration = 1L))
                assertNull(handoff.takePaste(editor)); assertTrue(rejected.all { it == '\u0000' })
            }
            val oversized = CharArray(2049) { 'x' }
            handoff.offerPaste(oversized, editor, dev.zeroinput.ime.ui.StegoField.SECRET, expectedGeneration = 1L)
            assertNull(handoff.takePaste(editor)); assertTrue(oversized.all { it == '\u0000' })
            val revoked = "public revoked".toCharArray()
            handoff.offerPaste(revoked, editor, dev.zeroinput.ime.ui.StegoField.SECRET, expectedGeneration = 1L)
            settings.stegoDefaults = original.copy(vaultPaste = false)
            assertNull(handoff.takePaste(editor)); assertTrue(revoked.all { it == '\u0000' })
            val denied = "public denied".toCharArray()
            assertFalse(handoff.offerPaste(denied, editor, dev.zeroinput.ime.ui.StegoField.SECRET, expectedGeneration = 1L))
            assertNull(handoff.takePaste(editor)); assertTrue(denied.all { it == '\u0000' })
        } finally { handoff.destroy(); settings.stegoDefaults = original }
    }
    @Test fun pastedTextIsOneUseBoundToOriginalEditorAndClearedOnRevocation() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        var generation = 1L
        val handoff = StegoHandoff(context, settings) { generation }
        val editor = dev.zeroinput.ime.clipboard.PasteEditorIdentity("public.fixture", 1, 1)
        try {
            val chars = "public cover".toCharArray()
            handoff.offerPaste(chars, editor, dev.zeroinput.ime.ui.StegoField.COVER, expectedGeneration = generation)
            handoff.leavePasteEditor()
            handoff.observePasteEditor(editor)
            assertNull(handoff.takeFile(editor))
            val accepted = requireNotNull(handoff.takePaste(editor))
            assertEquals(dev.zeroinput.ime.ui.StegoField.COVER, accepted.target)
            assertEquals("public cover", String(requireNotNull(accepted.text)))
            assertNull(handoff.takePaste(editor))
            accepted.close(); assertTrue(chars.all { it == '\u0000' })
            for (revoke in listOf<() -> Unit>({ generation++ }, { settings.incognitoMode = !settings.incognitoMode },
                    { handoff.takePaste(editor.copy(fieldId = 2)); Unit },
                    { handoff.observePasteEditor(editor); handoff.leavePasteEditor() }, { handoff.close() })) {
                val stale = "public stale".toCharArray()
                handoff.offerPaste(stale, editor, dev.zeroinput.ime.ui.StegoField.COVER, expectedGeneration = generation)
                revoke()
                assertNull(handoff.takePaste(editor))
                assertTrue(stale.all { it == '\u0000' })
            }
        } finally { handoff.destroy() }
    }
    @Before fun allowTheFixtureToRegisterItsPrivateScreenReceiver() {
        val application = RuntimeEnvironment.getApplication()
        org.robolectric.Shadows.shadowOf(application)
            .grantPermissions("${application.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        SettingsRepository(application).secureClipboardEnabled = true
    }

    @Test fun lateReadCannotRequeueAfterVaultDisableOrBecomePartOfANewerDeletionGeneration() {
        val context: Context = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(context)
        var generation = 1L
        val handoff = StegoHandoff(context, settings) { generation }
        val editor = dev.zeroinput.ime.clipboard.PasteEditorIdentity("public.fixture", 1, 1)
        try {
            settings.secureClipboardEnabled = false
            val disabled = "public revoked".toCharArray()
            assertFalse(handoff.offerPaste(disabled, editor, dev.zeroinput.ime.ui.StegoField.SECRET, 1L))
            assertTrue(disabled.all { it == '\u0000' })
            settings.secureClipboardEnabled = true
            generation++
            val stale = "public old generation".toCharArray()
            val carrier = "public old carrier".toCharArray()
            assertFalse(handoff.offerPaste(stale, editor, dev.zeroinput.ime.ui.StegoField.COVER, 1L, carrier))
            assertTrue(stale.all { it == '\u0000' } && carrier.all { it == '\u0000' })
            assertFalse(handoff.hasPaste())
            assertNull(handoff.takePaste(editor))
        } finally { handoff.destroy() }
    }

    @Test fun replayedOrMissingTokenCannotDiscardANewerSaveDraft() {
        val context: Context = RuntimeEnvironment.getApplication()
        val handoff = StegoHandoff(context, SettingsRepository(context)) { 1L }
        val first = "public old draft".toCharArray()
        val second = "public new draft".toCharArray()
        try {
            val old = handoff.put(StegoHandoff.Request(StegoHandoff.Kind.SAVE, first))
            val newest = handoff.put(StegoHandoff.Request(StegoHandoff.Kind.SAVE, second))
            assertTrue(first.all { it == '\u0000' })
            assertNull(handoff.take(old))
            assertNull(handoff.take(null))
            assertEquals("public new draft", String(second))
            val accepted = requireNotNull(handoff.take(newest))
            try { assertSame(second, accepted.text) } finally { accepted.close() }
            assertTrue(second.all { it == '\u0000' })
        } finally { handoff.destroy() }
    }

    @Test fun matchingTokenWithAnOldDeletionGenerationIsRejectedAndCleared() {
        val context: Context = RuntimeEnvironment.getApplication()
        var generation = 1L
        val handoff = StegoHandoff(context, SettingsRepository(context)) { generation }
        val chars = "public stale draft".toCharArray()
        try {
            val token = handoff.put(StegoHandoff.Request(StegoHandoff.Kind.SAVE, chars))
            generation++
            assertNull(handoff.take(token))
            assertTrue(chars.all { it == '\u0000' })
        } finally { handoff.destroy() }
    }
}
