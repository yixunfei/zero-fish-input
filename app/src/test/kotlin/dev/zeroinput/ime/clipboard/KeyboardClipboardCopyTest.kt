package dev.zeroinput.ime.clipboard

import android.os.Handler
import android.os.Looper
import dev.zeroinput.ime.R
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.ui.ClipboardCopyUi
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class KeyboardClipboardCopyTest {
    @Test fun startingAuthenticationNearTheEndOfReviewAllowsReturnAfterTheReviewDeadline() = withCopy { fixture ->
        val loop = shadowOf(Looper.getMainLooper())
        fixture.copy.offer(fixture.draft, fixture.vault.captureGeneration(), source, 1, enabled = true)
        loop.idleFor(119, TimeUnit.SECONDS)
        fixture.copy.act(1, source)
        loop.idleFor(2, TimeUnit.SECONDS)
        fixture.completeAuthentication()
        fixture.copy.bindReturnedEditor(2, source)
        assertEquals(ClipboardCopyUi.ConfirmSave, fixture.ui)
    }

    @Test fun cancelledAuthenticationAndExpiredAuthenticationHaveDistinctFeedbackAndNoLateConfirmation() {
        for (timeout in listOf(false, true)) withCopy { fixture ->
            val failures = mutableListOf<Int>()
            fixture.onAuthenticationFailed = { failures += it }
            fixture.reviewAndAuthenticate()
            if (timeout) shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS)
            fixture.completeAuthentication(null)
            fixture.completeAuthentication()
            fixture.copy.bindReturnedEditor(2, source)
            assertNull(fixture.ui)
            val expected = if (timeout) R.string.clipboard_copy_expired else R.string.authentication_failed
            assertEquals(listOf(expected), failures)
            assertEquals(0, fixture.vault.count())
        }
    }

    @Test fun aGrantThatExpiresBeforeItsCallbackCannotRenewTheConfirmation() = withCopy { fixture ->
        val failures = mutableListOf<Int>()
        fixture.onAuthenticationFailed = { failures += it }
        val grant = AuthenticationGrant.afterSuccessfulSystemAuthentication()
        val loop = shadowOf(Looper.getMainLooper())
        loop.idleFor(2, TimeUnit.SECONDS)
        fixture.reviewAndAuthenticate()
        loop.idleFor(28, TimeUnit.SECONDS)
        fixture.completeAuthentication(grant)
        fixture.copy.bindReturnedEditor(2, source)
        assertNull(fixture.ui)
        assertEquals(listOf(R.string.clipboard_copy_expired), failures)
        assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
    }

    @Test fun cancellingAQueuedSaveReleasesTheSingleSlotWithoutInterruptingAnotherTask() {
        val worker = BoundedExecutors.singleThread("fixture-copy", 1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fixture = Fixture(worker)
        try {
            val running = worker.submit { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            fixture.saveFirstCopy()
            fixture.copy.cancel()
            val replacement = worker.submit {}
            release.countDown()
            running.get(5, TimeUnit.SECONDS)
            replacement.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, fixture.vault.count())
            assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
        } finally {
            release.countDown()
            fixture.copy.close()
            worker.shutdownNow()
        }
    }

    @Test fun closingAfterCommitDeliversTheReceiptWithoutRetainingTheDraftOrChangingNewerSettings() {
        for (settingsChanged in listOf(false, true)) withCopy { fixture ->
            val results = mutableListOf<Pair<ClipboardSaveOutcome, Boolean>>()
            fixture.onSaved = { outcome, enable -> results += outcome to enable }
            fixture.saveFirstCopy()
            fixture.worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, fixture.vault.count())
            assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
            fixture.copy.cancel()
            if (settingsChanged) fixture.copy.settingsChanged()
            fixture.copy.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(ClipboardSaveOutcome.SAVED to !settingsChanged), results)
            assertNull(fixture.ui)
        }
    }

    @Test fun aLateReceiptCannotDismissANewerReviewOrReviveADeletedVaultOrClosedService() {
        for (action in listOf("new", "delete", "shutdown")) withCopy { fixture ->
            val results = mutableListOf<Pair<ClipboardSaveOutcome, Boolean>>()
            fixture.onSaved = { outcome, enable -> results += outcome to enable }
            fixture.saveFirstCopy()
            fixture.worker.submit {}.get(5, TimeUnit.SECONDS)
            fixture.copy.cancel()
            when (action) {
                "new" -> {
                    fixture.draft = ClipboardImportRequest("other".toCharArray())
                    fixture.copy.offer(fixture.draft, fixture.vault.captureGeneration(), source, 3, enabled = false)
                }
                "delete" -> fixture.vault.purge()
                "shutdown" -> fixture.copy.close()
            }
            shadowOf(Looper.getMainLooper()).idle()
            if (action == "new") {
                assertEquals(ClipboardCopyUi.Review(5, true), fixture.ui)
                assertEquals(listOf(ClipboardSaveOutcome.SAVED to true), results)
            } else {
                assertTrue(results.isEmpty())
                assertNull(fixture.ui)
            }
        }
    }

    @Test fun revocationBeforeTheWorkerStartsStillCancelsTheWrite() = withCopy { fixture ->
        val release = CountDownLatch(1)
        fixture.worker.execute { check(release.await(5, TimeUnit.SECONDS)) }
        try {
            fixture.saveFirstCopy()
            fixture.copy.settingsChanged()
        } finally { release.countDown() }
        fixture.worker.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, fixture.vault.count())
        assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
    }

    @Test fun capacityReachedAfterReviewDoesNotEnableTheVaultOrReplayTheDraft() = withCopy { fixture ->
        val vault = fixture.vault
        fun grant() = AuthenticationGrant.afterSuccessfulSystemAuthentication()
        repeat(99) { vault.add("", "public fixture", grant()) }
        fixture.reviewAndAuthenticate(enabled = false)
        fixture.completeAuthentication()
        fixture.copy.bindReturnedEditor(2, source)
        val last = vault.add("", "public fixture", grant())
        val results = mutableListOf<Pair<ClipboardSaveOutcome, Boolean>>()
        fixture.onSaved = { outcome, enable -> results += outcome to enable }
        fixture.copy.act(2, source)
        fixture.worker.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(ClipboardSaveOutcome.FULL to false), results)
        assertEquals(100, vault.count())
        assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
        assertNull(fixture.ui)

        assertTrue(vault.remove(last.id, grant()))
        fixture.copy.act(2, source)
        assertEquals(99, vault.count())
        fixture.draft = ClipboardImportRequest("second fixture".toCharArray())
        fixture.reviewAndAuthenticate(enabled = false)
        fixture.completeAuthentication()
        fixture.copy.bindReturnedEditor(3, source)
        fixture.copy.act(3, source)
        fixture.worker.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(ClipboardSaveOutcome.FULL to false, ClipboardSaveOutcome.SAVED to true), results)
        assertEquals(100, vault.count())
    }

    @Test fun rejectedSaveResultDeliveryClearsThePendingDraft() = withCopy { fixture ->
        fixture.reviewAndAuthenticate()
        fixture.completeAuthentication()
        fixture.copy.bindReturnedEditor(2, source)
        fixture.rejectPosts = true
        fixture.copy.act(2, source)
        fixture.worker.submit {}.get(5, TimeUnit.SECONDS)

        assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
        assertFalse(fixture.copy.awaitingReturn)
        assertFalse(fixture.copy.isAuthenticating)
        // The save itself completed. Only its UI result callback was rejected.
        assertEquals(1, fixture.vault.count())
    }

    @Test fun rejectedDeadlineDeliveryClosesTheOfferedDraft() = withCopy { fixture ->
        fixture.rejectDelayedPosts = true
        fixture.copy.offer(fixture.draft, fixture.vault.captureGeneration(), source, 1, enabled = true)

        assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
        assertFalse(fixture.copy.awaitingReturn)
        assertNull(fixture.ui)
    }

    @Test fun brokerWindowDoesNotCancelOrReceiveSaveConfirmation() = withCopy { fixture ->
        fixture.reviewAndAuthenticate()
        fixture.copy.leaveEditor()
        val broker = PasteEditorIdentity("dev.zeroinput.ime", 0, android.text.InputType.TYPE_NULL)
        fixture.copy.editorStarted(broker)
        fixture.completeAuthentication()
        fixture.copy.bindReturnedEditor(2, broker)
        assertTrue(fixture.copy.awaitingReturn)
        assertEquals(ClipboardCopyUi.Authenticating, fixture.ui)
        fixture.copy.bindReturnedEditor(3, source)
        assertEquals(ClipboardCopyUi.ConfirmSave, fixture.ui)
    }

    @Test fun differentEditorRevokesTheDraftAndLateAuthenticationCannotRestoreIt() = withCopy { fixture ->
        fixture.reviewAndAuthenticate()
        fixture.copy.leaveEditor()
        fixture.copy.editorStarted(source.copy(fieldId = 9))
        fixture.completeAuthentication()
        fixture.copy.bindReturnedEditor(2, source)
        assertNull(fixture.ui)
        assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
        assertEquals(0, fixture.vault.count())
    }

    @Test fun deletingTheVaultBetweenAuthenticationAndSaveInvalidatesTheDraft() = withCopy { fixture ->
        fixture.reviewAndAuthenticate()
        fixture.completeAuthentication()
        fixture.copy.bindReturnedEditor(2, source)
        assertEquals(ClipboardCopyUi.ConfirmSave, fixture.ui)
        fixture.vault.purge()
        fixture.copy.act(2, source)
        assertNull(fixture.ui)
        assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
        assertEquals(0, fixture.vault.count())
    }

    @Test fun authorizedDraftExpiresWithoutSaving() = withCopy { fixture ->
        fixture.reviewAndAuthenticate()
        fixture.completeAuthentication()
        fixture.copy.bindReturnedEditor(2, source)
        assertEquals(ClipboardCopyUi.ConfirmSave, fixture.ui)
        shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS)
        fixture.copy.act(2, source)
        assertNull(fixture.ui)
        assertEquals(ClipboardImportRequest.Phase.CLOSED, fixture.draft.phase)
        assertEquals(0, fixture.vault.count())
    }

    private fun withCopy(test: (Fixture) -> Unit) {
        val fixture = Fixture()
        try { test(fixture) } finally {
            fixture.copy.cancel()
            fixture.worker.shutdownNow()
        }
    }

    private class Fixture(val worker: ExecutorService = Executors.newSingleThreadExecutor()) {
        val vault = SecureClipboardVault(MemoryStore(), MemoryStore())
        var onAuthenticationFailed: (Int) -> Unit = { fail() }
        val handler = Handler(Looper.getMainLooper())
        var draft = ClipboardImportRequest("public fixture".toCharArray())
        var onSaved: (ClipboardSaveOutcome, Boolean) -> Unit = { _, _ -> fail("A revoked draft cannot save") }
        var ui: ClipboardCopyUi? = null
        private var authenticate: ((AuthenticationGrant?) -> Unit)? = null
        var rejectPosts = false
        var rejectDelayedPosts = false
        val copy = KeyboardClipboardCopy(handler, worker, vault, "dev.zeroinput.ime",
            authenticate = { authenticate = it; AutoCloseable {} }, render = { ui = it },
            onAuthenticated = {}, onAuthenticationFailed = { onAuthenticationFailed(it) },
            onSaved = { outcome, enable -> onSaved(outcome, enable) },
            postMain = { runnable -> !rejectPosts && handler.post(runnable) },
            postDelayedMain = { runnable, delay -> !rejectDelayedPosts && handler.postDelayed(runnable, delay) })

        fun reviewAndAuthenticate(enabled: Boolean = true) {
            copy.offer(draft, vault.captureGeneration(), source, 1, enabled)
            copy.act(1, source)
            assertEquals(ClipboardCopyUi.Authenticating, ui)
        }

        fun completeAuthentication(grant: AuthenticationGrant? = AuthenticationGrant.afterSuccessfulSystemAuthentication()) {
            checkNotNull(authenticate).invoke(grant)
        }

        fun saveFirstCopy() {
            reviewAndAuthenticate(enabled = false)
            completeAuthentication()
            copy.bindReturnedEditor(2, source)
            copy.act(2, source)
            assertEquals(ClipboardCopyUi.Saving, ui)
        }
    }

    private class MemoryStore : EncryptedStore {
        private var content: ByteArray? = null
        override fun read() = content?.copyOf()
        override fun write(plaintext: ByteArray) { content = plaintext.copyOf(); plaintext.fill(0) }
        override fun delete(deleteKey: Boolean) { content?.fill(0); content = null }
    }

    private companion object {
        val source = PasteEditorIdentity("dev.fixture", 7, android.text.InputType.TYPE_CLASS_TEXT)
    }
}
