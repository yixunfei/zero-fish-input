package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.AiAttachment
import org.junit.Assert.*
import org.junit.Test

class AiContentInboxTest {
    @Test fun invalidInputCannotReplaceOrExtendThePreviousTransfer() {
        var time = 0L
        val inbox = manualInbox { time }
        val previous = content()
        inbox.put(previous)
        time = AiContentInbox.LIFETIME_MS - 1
        for (text in listOf("a\u000Cb", "a\u007F", "a\u0085", "\uD83D", "\uDE00")) {
            val rejected = AiImportedContent(text.toCharArray(), emptyList())
            assertEquals(AiContentInbox.PutResult.INVALID_TEXT, inbox.put(rejected))
            assertTrue(rejected.text.all { it == '\u0000' })
            assertEquals(false, inbox.claimIfAccepted { assertSame(previous, it); false })
        }
        time++
        assertNull(inbox.take())
        assertTrue(previous.attachments.single().bytes.all { it == 0.toByte() })
    }

    @Test fun permittedWhitespaceAndAttachmentsSurviveUntilTheContextAllowsTheWholeBatch() {
        val inbox = manualInbox { 0L }
        val text = "a\r\n\tb"
        val attachment = AiAttachment("text/plain", "fixture".toByteArray(), "fixture.txt")
        assertEquals(AiContentInbox.PutResult.READY, inbox.put(AiImportedContent(text.toCharArray(), listOf(attachment))))
        assertEquals(false, inbox.claimIfAccepted { false })
        checkNotNull(inbox.take()).use {
            assertEquals(text, importedReferences(String(it.text)).single().text)
            assertArrayEquals("fixture".toByteArray(), it.attachments.single().bytes)
        }
    }

    @Test fun deadlineActivelyClearsUnclaimedBuffersAndNeverTouchesTheirSuccessors() {
        var time = 0L
        val timers = mutableListOf<Runnable>()
        val cancelled = mutableListOf<Runnable>()
        val inbox = AiContentInbox({ delay, task ->
            assertEquals(AiContentInbox.LIFETIME_MS, delay)
            timers += task
            AutoCloseable { cancelled += task }
        }) { time }
        val first = content()
        inbox.put(first)
        val second = content()
        inbox.put(second)
        assertTrue(timers[0] in cancelled)
        timers[0].run()
        assertEquals("fixture", String(second.text))
        assertTrue(inbox.claimIfAccepted { true } == true)
        assertTrue(timers[1] in cancelled)
        val last = content()
        inbox.put(last)
        time = AiContentInbox.LIFETIME_MS
        timers[1].run()
        assertEquals("fixture", String(second.text))
        assertEquals("fixture", String(last.text))
        timers[2].run()
        assertTrue(last.text.all { it == '\u0000' })
        assertTrue(last.attachments.single().bytes.all { it == 0.toByte() })
        second.close()
    }

    @Test fun rejectedDeadlineSubmissionWipesTheTransfer() {
        val inbox = AiContentInbox({ _, _ -> null }) { 0L }
        val value = content()
        assertEquals(AiContentInbox.PutResult.UNAVAILABLE, inbox.put(value))
        assertTrue(value.text.all { it == '\u0000' })
        assertTrue(value.attachments.single().bytes.all { it == 0.toByte() })
        assertFalse(inbox.available())
    }

    @Test fun failedReplacementCannotRetireThePreviousDeadline() {
        var expiry: Runnable? = null
        val inbox = AiContentInbox({ _, task ->
            if (expiry == null) {
                expiry = task
                AutoCloseable {}
            } else null
        }) { 0L }
        val previous = content()
        assertEquals(AiContentInbox.PutResult.READY, inbox.put(previous))
        assertEquals(AiContentInbox.PutResult.UNAVAILABLE, inbox.put(content()))
        assertEquals(false, inbox.claimIfAccepted { assertSame(previous, it); false })
        checkNotNull(expiry).run()
        assertFalse(inbox.available())
        assertTrue(previous.text.all { it == '\u0000' })
    }

    private fun manualInbox(clock: () -> Long) = AiContentInbox({ _, _ -> AutoCloseable {} }, clock)

    @Test fun rejectedImportCanBeRetriedWithoutExtendingItsOriginalDeadline() {
        var time = 0L
        val inbox = manualInbox { time }
        val value = content()
        inbox.put(value)
        assertEquals(false, inbox.claimIfAccepted { false })
        assertEquals("fixture", String(value.text))
        assertTrue(inbox.available())
        time = AiContentInbox.LIFETIME_MS - 1
        assertEquals(false, inbox.claimIfAccepted { false })
        time++
        assertNull(inbox.claimIfAccepted { error("Expired content must not be offered") })
        assertTrue(value.text.all { it == '\u0000' })
        assertTrue(value.attachments.single().bytes.all { it == 0.toByte() })
    }

    @Test fun acceptedRetryTransfersOwnershipExactlyOnce() {
        val inbox = manualInbox { 0L }
        val value = content()
        inbox.put(value)
        assertEquals(false, inbox.claimIfAccepted { false })
        assertEquals(true, inbox.claimIfAccepted { assertSame(value, it); true })
        assertNull(inbox.claimIfAccepted { true })
        inbox.clear()
        assertEquals("fixture", String(value.text))
        value.close()
    }

    @Test fun replacementExpiryAndClearWipeUnclaimedContent() {
        var time = 0L
        val inbox = manualInbox { time }
        val first = content()
        inbox.put(first)
        inbox.put(content())
        assertTrue(first.text.all { it == '\u0000' })
        assertTrue(first.attachments.single().bytes.all { it == 0.toByte() })
        assertTrue(inbox.available())
        time = AiContentInbox.LIFETIME_MS
        assertNull(inbox.take())
        val last = content()
        inbox.put(last)
        inbox.clear()
        assertFalse(inbox.available())
        assertTrue(last.attachments.single().bytes.all { it == 0.toByte() })
    }

    @Test fun contentCanOnlyBeClaimedOnceAndOwnershipMovesToTheSession() {
        val inbox = manualInbox { 0L }
        val value = content()
        inbox.put(value)
        assertSame(value, inbox.take())
        assertNull(inbox.take())
        inbox.clear()
        assertEquals("fixture", String(value.text))
        value.close()
        assertTrue(value.text.all { it == '\u0000' })
    }

    private fun content() = AiImportedContent("fixture".toCharArray(),
        listOf(AiAttachment("text/plain", "public fixture".toByteArray(), "note.txt")))
}
