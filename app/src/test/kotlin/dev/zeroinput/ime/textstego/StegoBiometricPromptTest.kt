package dev.zeroinput.ime.textstego

import android.app.Application
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class StegoBiometricPromptTest {
    @Test fun fatalKeyInitializationStillDeliversFailureBeforePropagating() {
        val results = mutableListOf<javax.crypto.Mac?>()
        val prompt = StegoBiometricPrompt(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()),
            worker = Executor { it.run() }, beginKey = { throw AssertionError("Public key fixture failure") },
            complete = results::add)

        assertThrows(AssertionError::class.java) { prompt.start(encrypt = true) { true } }
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(null), results)
        prompt.close()
    }
}
