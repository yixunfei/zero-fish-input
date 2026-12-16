package dev.zeroinput.ime.clipboard

import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class KeyboardSecurePasteTest {
    @Test fun cancellationDuringResetStopsWriteEvenIfTheSamePanelReturns() = withPaste {
        start(reset = { paste.cancel() })
        receive().invoke()
        assertEquals(0, writes)
        assertTrue(completions.isEmpty())
    }

    @Test fun clearedVaultOrLostEligibilityDuringResetCannotDeliverEarlierPlaintext() = withPaste {
        start(reset = { visible = false })
        receive().invoke()
        visible = true
        start(reset = { bound = false })
        receive().invoke()
        bound = true
        start(reset = { vault.purge() })
        receive().invoke()
        assertEquals(0, writes)
        assertTrue(completions.isEmpty())
    }

    @Test fun editorCallbackCannotCloseANewerPanelOrShowAStaleFailure() = withPaste {
        for (accepted in listOf(true, false)) {
            start(write = { paste.cancel(); accepted })
            receive().invoke()
        }
        assertEquals(2, writes)
        assertTrue(completions.isEmpty())
    }

    @Test fun nestedAndRepeatedCompletionCannotReplayThePaste() = withPaste {
        lateinit var callback: () -> Unit
        start(reset = { callback() }, write = { callback(); true })
        callback = receive()
        callback()
        callback()
        assertEquals(1, writes)
        assertEquals(listOf(true), completions)
    }

    @Test fun olderDeliveryCannotConsumeOrClearItsReplacement() = withPaste {
        start()
        val old = receive()
        start(reset = { start() })
        old()
        receive().invoke()
        assertEquals(0, writes)
        receive().invoke()
        assertEquals(1, writes)
        assertEquals(listOf(true), completions)
    }

    @Test fun missingItemAndRejectedWriteFailOnceWithoutRetry() = withPaste {
        start(id = "missing")
        receive().invoke()
        start(write = { false })
        receive().invoke()
        assertEquals(1, writes)
        assertEquals(listOf(false, false), completions)
    }

    @Test fun rejectedWorkerAndRevokedBindingDoNotConsumeAGrant() = withPaste {
        bound = false
        val revoked = start()
        worker.submit {}.get(5, TimeUnit.SECONDS)
        assertTrue(revoked.consume())
        worker.shutdownNow()
        bound = true
        assertTrue(start().consume())
        assertTrue(posts.isEmpty())
        assertTrue(completions.isEmpty())
    }

    @Test fun failedPostDropsItsPayloadAndCannotBeReplayedAfterAnotherConfirmation() = withPaste {
        acceptPost = false
        start()
        val dropped = receive()
        worker.submit {}.get(5, TimeUnit.SECONDS)
        dropped()
        assertEquals(0, writes)
        acceptPost = true
        start()
        receive().invoke()
        dropped()
        assertEquals(1, writes)
        assertEquals(listOf(true), completions)
    }

    private fun withPaste(test: Fixture.() -> Unit) {
        val fixture = Fixture()
        try { fixture.test() } finally {
            fixture.paste.cancel()
            fixture.worker.shutdownNow()
            fixture.vault.purge()
        }
    }

    private class Fixture {
        val worker = Executors.newSingleThreadExecutor()
        val posts = LinkedBlockingQueue<() -> Unit>()
        val vault = SecureClipboardVault(MemoryStore(), MemoryStore())
        @Volatile var acceptPost = true
        val paste = KeyboardSecurePaste(worker, { posts.offer(it) && acceptPost }, vault)
        private val item = vault.add("", "public fixture", AuthenticationGrant.afterSuccessfulSystemAuthentication())
        val completions = mutableListOf<Boolean>()
        var writes = 0
        @Volatile var bound = true
        var visible = true

        fun receive() = checkNotNull(posts.poll(5, TimeUnit.SECONDS))

        fun start(id: String = item.id, reset: () -> Unit = {}, write: () -> Boolean = { true }): AuthenticationGrant {
            val grant = AuthenticationGrant.afterSuccessfulSystemAuthentication()
            val caller = Thread.currentThread()
            paste.start(ConfirmedSecurePaste(id, vault.captureGeneration(), grant),
                isBound = { bound },
                canDeliver = { assertSame(caller, Thread.currentThread()); visible },
                reset = reset,
                commit = { assertTrue(it == "public fixture"); writes++; write() },
                finish = { completions.add(it) },
            )
            return grant
        }
    }

    private class MemoryStore : EncryptedStore {
        private var content: ByteArray? = null
        override fun read() = content?.copyOf()
        override fun write(plaintext: ByteArray) {
            content?.fill(0)
            content = plaintext.copyOf()
            plaintext.fill(0)
        }
        override fun delete(deleteKey: Boolean) { content?.fill(0); content = null }
    }
}
