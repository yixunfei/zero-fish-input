package dev.zeroinput.ime.clipboardguard

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ClipboardGuardRuntimeTest {
    @Test fun changesDuringRegistrationConvergeToTheLastPolicyWithoutAnExtraWakeup() {
        val context: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = ClipboardGuardPreferences(context).apply { options = ClipboardGuardOptions(listening = true) }
        val entering = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val subscriptions = AtomicInteger()
        val clears = AtomicInteger()
        val worker = Executors.newSingleThreadExecutor()
        val port = object : SystemClipboardPort {
            override fun timestamp() = 1L
            override fun clear() { clears.incrementAndGet() }
            override fun listen(onChanged: () -> Unit): AutoCloseable {
                subscriptions.incrementAndGet()
                ready.countDown()
                return AutoCloseable { subscriptions.decrementAndGet() }
            }
        }
        val runtime = ClipboardGuardRuntime(context, prefs, { port }, { true }, worker,
            registerDefaultImeObserver = { entering.countDown(); check(resume.await(5, TimeUnit.SECONDS)) },
            unregisterDefaultImeObserver = {})
        try {
            assertTrue(entering.await(5, TimeUnit.SECONDS))
            runtime.attachIme()
            prefs.options = prefs.options.copy(authenticate = true, clearMode = ClipboardClearMode.CONFIRM)
            resume.countDown()
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, subscriptions.get())
            assertEquals(prefs.options, runtime.state.options)
            prefs.options = ClipboardGuardOptions()
            worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(0, subscriptions.get())
            assertEquals(0, clears.get())
            assertEquals(ClipboardGuardStatus.OFF, runtime.state.status)
        } finally {
            resume.countDown()
            runtime.close()
            prefs.close()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun registrationThatSucceedsBeforeThrowingIsStillUnregistered() {
        val context: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val preferences = ClipboardGuardPreferences(context).apply { options = ClipboardGuardOptions(listening = true) }
        val registered = AtomicInteger()
        val unregistered = AtomicInteger()
        val worker = Executors.newSingleThreadExecutor()
        val runtime = ClipboardGuardRuntime(context, preferences, isDefaultIme = { false }, worker = worker,
            registerDefaultImeObserver = { registered.incrementAndGet(); error("Uncertain Binder result") },
            unregisterDefaultImeObserver = { unregistered.incrementAndGet() })
        try {
            worker.submit {}.get(3, TimeUnit.SECONDS)
            assertEquals(1, registered.get())
            assertEquals(1, unregistered.get())
            assertEquals(ClipboardGuardStatus.FAILED, runtime.state.status)
        } finally {
            runtime.close()
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        }
        assertEquals(1, unregistered.get())
    }

    @Test fun closeStillDetachesWhenTheWorkerWasAlreadyShutDown() {
        val context: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val preferences = ClipboardGuardPreferences(context).apply { options = ClipboardGuardOptions(listening = true) }
        val registered = AtomicInteger()
        val unregistered = AtomicInteger()
        val worker = Executors.newSingleThreadExecutor()
        val runtime = ClipboardGuardRuntime(context, preferences, isDefaultIme = { false }, worker = worker,
            registerDefaultImeObserver = { registered.incrementAndGet() },
            unregisterDefaultImeObserver = { unregistered.incrementAndGet() })
        worker.submit {}.get(3, TimeUnit.SECONDS)
        worker.shutdown()

        runtime.close()

        assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        assertEquals(1, registered.get())
        assertEquals(1, unregistered.get())
    }
}
