package dev.zeroinput.ime.clipboardguard

import org.junit.Assert.*
import org.junit.Test

class SavedImportCleanupTest {
    @Test fun onlyMatchingLiveObservationReachesOneClearEvenWhenReplacementRacesIt() {
        var stamp: Long? = 10
        var calls = 0
        var current = true
        var afterInspect = {}
        var fail = false
        val port = object : SystemClipboardPort {
            override fun timestamp() = stamp.also { afterInspect() }
            override fun clear() { calls++; if (fail) throw SecurityException(); stamp = null }
            override fun listen(onChanged: () -> Unit): AutoCloseable = error("listener")
        }
        fun clear() = clearObservedImport(port, 10) { current }
        stamp = null
        assertEquals(ClipboardClearResult.EXPIRED, clear())
        stamp = 11
        assertEquals(ClipboardClearResult.EXPIRED, clear())
        stamp = 10
        afterInspect = { current = false }
        assertEquals(ClipboardClearResult.EXPIRED, clear())
        assertEquals(0, calls)
        current = true
        afterInspect = { stamp = 11 }
        assertEquals(ClipboardClearResult.CLEARED, clear())
        assertNull(stamp)
        stamp = 10
        fail = true
        assertEquals(ClipboardClearResult.FAILED, clear())
        assertEquals(2, calls)
    }

    @Test fun importIsIndependentAndCannotCoexistWithAutomaticCleanup() {
        assertFalse(ClipboardGuardOptions(listening = true).normalized().foregroundImport)
        assertFalse(ClipboardGuardOptions(clearMode = ClipboardClearMode.AUTOMATIC, foregroundImport = true).normalized().foregroundImport)
        val conflict = ClipboardGuardOptions(
            clearMode = ClipboardClearMode.AUTOMATIC, foregroundImport = true, authenticate = true,
        ).normalized()
        assertEquals(ClipboardClearMode.CONFIRM, conflict.clearMode)
        assertFalse(conflict.foregroundImport)
        assertTrue(ClipboardGuardOptions(foregroundImport = true, authenticate = true).normalized().foregroundImport)
    }
}
