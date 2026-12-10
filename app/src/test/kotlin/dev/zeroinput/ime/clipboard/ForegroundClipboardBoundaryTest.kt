package dev.zeroinput.ime.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import dev.zeroinput.security.AuthenticationGrant
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ForegroundClipboardBoundaryTest {
    @Test fun platformClockCountsDeepSleepInBothReviewAndGrantDeadlines() {
        val original = charArrayOf('a')
        ClipboardImportRequest(original).use { review ->
            ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(120))
            assertFalse(review.beginAuthentication())
            assertEquals(0, original[0].code)
        }
        checkNotNull(ClipboardImportText.parse("public fixture")).use { review ->
            assertTrue(review.beginAuthentication())
            val grant = AuthenticationGrant.afterSuccessfulSystemAuthentication()
            assertTrue(review.authorize(grant.deadlineMillis))
            ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(30))
            assertNull(review.copyText())
            assertFalse(review.beginSave())
        }
    }

    @Test fun queuedExpiredRevokedAndRepeatedReadsHaveNoSecondAcquisition() {
        var time = 0L
        var live = false
        var reads = 0
        fun permit() = ImportReadPermit({ time }, { live })
        fun take(p: ImportReadPermit) = p.acquire { reads++; VaultImportSample(charArrayOf('A'), 1L) }
        val denied = permit()
        assertNull(take(denied))
        live = true
        assertNull(take(denied))
        val expired = permit()
        time = 5_000L
        assertNull(take(expired))
        assertEquals(0, reads)
        val valid = permit()
        take(valid)?.close()
        assertNull(take(valid))
        assertEquals(1, reads)
        val buffer = charArrayOf('A')
        assertNull(permit().acquire { live = false; VaultImportSample(buffer, 1L) })
        assertEquals(0, buffer.single().code)
        live = true
        assertNull(permit().acquire { throw SecurityException() })
    }

    @Test fun parserAcceptsOnlyOneDirectPlainTextAndDropsStyles() {
        val plain = " A\n👩🏽‍💻e\u0301\u200f "
        fun parse(clip: ClipData) = ForegroundClipboardImportReader.sample(clip)
        val legal = listOf(ClipData.newPlainText("", SpannableString(plain)),
            ClipData(ClipDescription("", arrayOf("text/html", "text/plain")), ClipData.Item(plain, "<b>ignored</b>")), ClipData.newPlainText("", "a".repeat(8192)))
        legal.forEachIndexed { index, clip ->
            val sample = checkNotNull(parse(clip)) { "Missing legal fixture $index" }
            assertTrue("legal fixture $index", sample.text.contentEquals(clip.getItemAt(0).text.toString().toCharArray()))
            sample.close()
            assertTrue(sample.text.all { it.code == 0 })
        }
        val invalid = listOf("", " \n ", "a\u0000", "\ud800", "\udc00", "x".repeat(8193)).map { ClipData.newPlainText("", it) } +
            listOf(ClipData.newRawUri("", Uri.parse("content://fixture/id")), ClipData.newIntent("", Intent()),
                ClipData(ClipDescription("", arrayOf("text/html")), ClipData.Item("html")),
                ClipData.newPlainText("", "first").apply { addItem(ClipData.Item("other")) })
        invalid.forEachIndexed { i, clip -> assertNull("invalid fixture $i", parse(clip)) }
    }

    @Test fun duplicatesReorderUndoAndOverlapPreserveOriginalBuffers() {
        val ids = listOf("a", "b", "c")
        val session = ClipboardAssembly(ids)
        val chunks = listOf("aba", "bab", "bab").map(String::toCharArray)
        for (i in ids.indices) assertTrue(session.accept(ids[i], chunks[i]))
        fun result(trial: Boolean) = String(checkNotNull(session.preview(false, trial)))
        assertEquals("abababbab", result(false))
        assertEquals("abab", result(true))
        session.move("c", -1)
        assertEquals(listOf("a", "c", "b"), session.order)
        session.remove("c")
        session.undo()
        assertEquals(listOf("a", "c", "b"), session.order)
        session.close()
        assertTrue(chunks.flattenChars().all { it.code == 0 })
    }

    @Test fun overlapCannotSplitGraphemesAndSeparatorCannotOverflow() {
        fun trial(left: String, right: String): String = ClipboardAssembly(listOf("a", "b")).use {
            assertTrue(it.accept("a", left.toCharArray()))
            assertTrue(it.accept("b", right.toCharArray()))
            String(checkNotNull(it.preview(false, true)))
        }
        assertEquals("e\u0301\u0301x", trial("e\u0301", "\u0301x"))
        assertEquals("👩👩‍💻", trial("👩", "👩‍💻"))
        assertThrows(IllegalArgumentException::class.java) { ClipboardAssembly((1..9).map(Int::toString)) }
        val ids = (1..8).map(Int::toString)
        val s = ClipboardAssembly(ids)
        ids.forEach { assertTrue(s.accept(it, CharArray(1024) { 'x' })) }
        assertNull(s.preview(true, false))
        assertEquals(8192, s.preview(false, false)?.size)
        s.close()
    }

    @Test fun oversizedPreviewDoesNotExposeAnyOmittedText() {
        val ids = listOf("a", "b", "c")
        ClipboardAssembly(ids).use { session ->
            assertTrue(session.accept("a", CharArray(4100) { 'a' }.apply { this[lastIndex] = 'x' }))
            assertTrue(session.accept("b", charArrayOf('x', 'b')))
            assertTrue(session.accept("c", CharArray(4090) { 'c' }))
            var omissions = 0
            assertNull(session.preview(true, true) { _, _ -> omissions++ })
            assertEquals(0, omissions)
        }
    }

    @Test fun graphemeBoundariesAreComputedOnlyOnDemandAndReusedAfterReordering() {
        var analyses = 0
        ClipboardAssembly(listOf("a", "b", "c")) {
            analyses++
            clipboardBoundaries(it)
        }.use { session ->
            for (id in session.order) assertTrue(session.accept(id, charArrayOf('x')))
            assertEquals(3, session.preview(false, false)?.size)
            assertEquals(0, analyses)
            assertEquals(1, session.preview(false, true)?.size)
            session.move("c", -1)
            assertEquals(1, session.preview(false, true)?.size)
            assertEquals(3, analyses)
        }
    }

    @Test fun assemblyReleasesUndoOnlyPlaintextBeforeAcceptingWithinActiveBudget() {
        val removed = CharArray(5000) { 'a' }
        ClipboardAssembly(listOf("a", "b")).use { session ->
            assertTrue(session.accept("a", removed))
            session.remove("a")
            assertTrue(session.accept("b", CharArray(4000) { 'b' }))
            assertArrayEquals(CharArray(removed.size), removed)
            assertTrue(session.canUndo())
            assertTrue(session.undoNeedsRead())
            session.undo()
            assertFalse(session.loaded("a"))
            assertTrue(session.loaded("b"))
        }
    }

    @Test fun clipboardBoundaryIteratorPreservesEmojiAndCombiningCharacters() {
        val fixture = "A👩🏽‍💻e\u0301\r\nB"
        assertArrayEquals(intArrayOf(0, 1, 8, 10, 12, 13), clipboardBoundaries(fixture.toCharArray()))
        assertArrayEquals(intArrayOf(0), clipboardBoundaries(charArrayOf()))
    }

    private fun List<CharArray>.flattenChars() = flatMap { it.toList() }
}
