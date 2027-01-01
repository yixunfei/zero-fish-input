package dev.zeroinput.ime.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardImportRequestTest {
    @Test fun authenticationAndConfirmationEachUseTheirOwnDeadlineWithoutRenewingTheGrant() {
        var time = 0L
        val request = ClipboardImportRequest(charArrayOf('A'), now = { time })
        time = 119_000L
        assertTrue(request.beginAuthentication())
        time = 121_000L
        assertTrue(request.authorize(grantDeadline = 125_000L))
        time = 124_999L
        assertTrue(request.copyText() != null)
        time++
        assertFalse(request.beginSave())
        assertEquals(ClipboardImportRequest.Phase.CLOSED, request.phase)
    }

    @Test fun authenticationCannotBeRenewedOrCompletedAtItsDeadlineEvenWithAFreshGrant() {
        var time = 0L
        val buffer = charArrayOf('A')
        val request = ClipboardImportRequest(buffer, now = { time })
        assertTrue(request.beginAuthentication())
        time = 29_999L
        assertFalse(request.beginAuthentication())
        time++
        assertFalse(request.authorize(grantDeadline = 60_000L))
        assertEquals(ClipboardImportRequest.Phase.CLOSED, request.phase)
        assertEquals(0, buffer.single().code)
    }

    @Test fun delayedCleanupCannotExposeOrAdvanceAnExpiredRequest() {
        var time = 0L
        fun draft() = ClipboardImportRequest("fixture".toCharArray(), allowsAiImport = true, now = { time })
        val before = draft()
        time += 120_000L
        assertNull(before.copyForAi())
        assertFalse(before.beginAuthentication())
        val after = draft()
        assertTrue(after.beginAuthentication())
        assertTrue(after.authorize())
        time += 30_000L
        assertNull(after.copyText())
        assertFalse(after.beginSave())
    }

    @Test fun expiredGrantCannotBePreviewedOrCopiedByAQueuedSave() {
        var time = 0L
        val buffer = charArrayOf('A')
        val request = ClipboardImportRequest(buffer, now = { time })
        assertTrue(request.beginAuthentication())
        assertTrue(request.authorize(grantDeadline = 5L))
        assertTrue(request.beginSave())
        time = 5L
        assertNull(request.copyChars())
        assertFalse(request.isSaving())
        assertEquals(0, buffer.single().code)
    }

    @Test
    fun explicitExternalImportCanEnterAiOnlyWhileInReview() {
        val request = checkNotNull(ClipboardImportText.parse("public shared fixture", allowsAiImport = true, now = { 0L }))
        try {
            assertEquals("public shared fixture", request.copyForAi())
            request.beginAuthentication()
            assertNull(request.copyForAi())
            request.authorize()
            assertNull(request.copyForAi())
        } finally { request.close() }
        assertNull(request.copyForAi())
    }

    @Test
    fun privateSelectionDraftCannotBeCopiedIntoAiBeforeAuthentication() {
        val request = checkNotNull(ClipboardImportText.parse("public selection fixture", now = { 0L }))
        try { assertNull(request.copyForAi()) } finally { request.close() }
    }

    @Test
    fun authenticationAloneNeverStartsSavingAndDuplicateActionsAreRejected() {
        val request = ClipboardImportRequest("public fixture".toCharArray(), now = { 0L })
        assertNull(request.copyText())
        assertFalse(request.beginSave())
        assertFalse(request.authorize())
        assertTrue(request.beginAuthentication())
        assertFalse(request.beginAuthentication())
        assertFalse(request.beginSave())
        assertNull(request.copyText())
        assertTrue(request.authorize())
        assertFalse(request.authorize())
        assertFalse(request.isSaving())
        assertEquals("public fixture", request.copyText())
        assertTrue(request.beginSave())
        assertFalse(request.beginSave())
        assertFalse(request.authorize())
        request.close()
    }

    @Test
    fun cancellationAtEveryStageWipesDraftAndRejectsDelayedCallbacks() {
        for (stage in 0..3) {
            val buffer = "public fixture".toCharArray()
            val request = ClipboardImportRequest(buffer, now = { 0L })
            if (stage >= 1) request.beginAuthentication()
            if (stage >= 2) request.authorize()
            if (stage >= 3) request.beginSave()
            request.close()
            request.close()
            assertTrue(buffer.all { it == '\u0000' })
            assertNull(request.copyText())
            assertFalse(request.beginAuthentication())
            assertFalse(request.authorize())
            assertFalse(request.beginSave())
            assertFalse(request.isSaving())
        }
    }

    @Test
    fun oldRequestCannotAuthorizeOrSaveItsReplacement() {
        val old = ClipboardImportRequest("first fixture".toCharArray(), now = { 0L })
        old.beginAuthentication()
        old.close()
        val replacement = ClipboardImportRequest("second fixture".toCharArray(), now = { 0L })
        assertFalse(old.authorize())
        assertFalse(old.beginSave())
        assertEquals(ClipboardImportRequest.Phase.REVIEW, replacement.phase)
        assertNull(replacement.copyText())
        replacement.close()
    }

    @Test
    fun saveCopyUsesWipeableCharactersAndClosedRequestsRejectCopies() {
        val source = "private fixture".toCharArray()
        val request = ClipboardImportRequest(source, now = { 0L })
        request.beginAuthentication()
        request.authorize()
        request.beginSave()

        val copy = request.copyChars()
        assertEquals("private fixture", String(checkNotNull(copy)))
        request.close()
        assertTrue(source.all { it == '\u0000' })
        assertTrue(checkNotNull(copy).any { it != '\u0000' })
        checkNotNull(copy).fill('\u0000')
        assertTrue(copy.all { it == '\u0000' })
        assertNull(request.copyChars())
    }
}
