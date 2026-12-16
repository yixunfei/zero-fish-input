package dev.zeroinput.ime.glide

import android.app.Activity
import android.view.View
import dev.zeroinput.ime.R
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GlideWindowInterruptionTest {
    @Test fun detachingDuringTheFirstLetterStopsTheRestOfTheSliceAndTheSpace() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
            val panel = ZeroInputView(activity)
            activity.setContentView(panel)
            val sent = mutableListOf<InputCommand>()
            val queue = ArrayDeque<Runnable>()
            val replay = GlideCodeReplay("hello", true, { true }, { command ->
                sent += command
                if (sent.size == 1) activity.setContentView(View(activity))
            }, { queue.add(it); true }, { queue.remove(it) })
            panel.onGlideInterrupted = replay::cancel
            replay.start(false)
            queue.removeFirst().run()
            assertTrue(queue.isEmpty())
            assertEquals(listOf(InputCommand.Text("h")), sent)
            panel.release()
        } finally { owner.pause().stop().destroy() }
    }
}
