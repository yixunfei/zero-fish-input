package dev.zeroinput.ime.clipboard

import android.os.Handler
import android.os.Looper
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.ui.SecureClipboardItemUi
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ClipboardIndexLoaderTest {
    @Test fun firstLoadDistinguishesPendingFromVerifiedEmptyAndRetainsTheCurrentSnapshot() = withLoader {
        empty = true
        request()
        assertTrue(loading)
        assertFalse(failed)
        main.idle()
        assertFalse(loading)
        assertFalse(failed)
        assertTrue(rendered.last().isEmpty())

        empty = false
        request()
        assertFalse(loading)
        main.idle()
        request()
        assertFalse(loading)
        assertEquals("0", rendered.last().single().id)
        main.idle()
    }

    @Test fun failedLoadDropsTheSnapshotAndRetryShowsProgressUntilCompletion() = withLoader {
        request()
        main.idle()
        failLoad = true
        request()
        main.idle()
        assertTrue(failed)
        assertFalse(loading)
        assertTrue(rendered.last().isEmpty())
        failLoad = false
        request(retry = true)
        assertFalse(failed)
        assertTrue(loading)
        main.idle()
        assertFalse(loading)
        assertEquals("0", rendered.last().single().id)
    }

    @Test fun deletionBeforeMainThreadDeliverySuppressesTheLoadedIndex() = withLoader {
        request()
        generation.incrementAndGet()
        main.idle()
        assertTrue(rendered.all { it.isEmpty() })
        request()
        main.idle()
        assertEquals("1", rendered.last().single().id)
    }

    @Test fun refreshDropsTheCachedIndexEvenBeforeTheDeletionObserverRuns() = withLoader {
        request()
        main.idle()
        assertEquals("0", rendered.last().single().id)
        generation.incrementAndGet()
        rendered.clear()
        request()
        assertTrue(rendered.last().isEmpty())
        assertTrue(loading)
        main.idle()
        assertFalse(loading)
        assertEquals("1", rendered.last().single().id)
    }

    private fun withLoader(test: Fixture.() -> Unit) {
        val fixture = Fixture()
        try { fixture.test() } finally {
            fixture.loader.clear()
            fixture.worker.shutdownNow()
        }
    }

    private class Fixture {
        val worker = BoundedExecutors.singleThread("index-test", 2)
        val main = shadowOf(Looper.getMainLooper())
        val generation = AtomicLong()
        val rendered = mutableListOf<List<SecureClipboardItemUi>>()
        var loading = false
        var failed = false
        var empty = false
        var failLoad = false
        val loader = ClipboardIndexLoader(worker, Handler(Looper.getMainLooper()),
            load = {
                check(!failLoad)
                if (empty) emptyList() else listOf(SecureClipboardItemUi(generation.get().toString(), "fixture"))
            },
            generation = generation::get,
        ) { _, items, error, pending ->
            rendered += items
            failed = error
            loading = pending
        }

        fun request(retry: Boolean = false) {
            loader.refresh(retry) { true }
            worker.submit {}.get(5, TimeUnit.SECONDS)
        }
    }
}
