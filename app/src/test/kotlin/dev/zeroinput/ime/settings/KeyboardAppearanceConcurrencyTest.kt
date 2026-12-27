package dev.zeroinput.ime.settings

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ui.ExpandedCandidateDensity
import dev.zeroinput.ime.ui.KeyboardBackground
import dev.zeroinput.ime.ui.R as UiR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class KeyboardAppearanceConcurrencyTest {
    @Test fun staleControlsOnlyChangeTheEditedFieldEvenInsideCandidateOptions() {
        val page = Robolectric.buildActivity(KeyboardAppearanceActivity::class.java).setup()
        try {
            val activity = page.get()
            val settings = (activity.application as ZeroInputApplication).graph.settings
            val original = settings.keyboardAppearance
            fun click(label: Int) = activity.window.decorView.allViews().filterIsInstance<TextView>()
                .first { it.text.toString() == activity.getString(label) && it.isClickable }.performClick()
            click(R.string.appearance_section_keys)
            val radius = activity.window.decorView.allViews().filterIsInstance<SeekBar>().single { it.max == 20 }
            val published = original.copy(background = KeyboardBackground.IMAGE,
                imageRevision = "00000000-0000-0000-0000-000000000001", keySpacing = 5)
            settings.keyboardAppearance = published
            assertTrue(radius.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
            val rounded = published.copy(cornerRadius = original.cornerRadius + 1)
            assertEquals(rounded, SettingsRepository(activity).keyboardAppearance)

            click(UiR.string.expanded_candidates_heading)
            val removed = rounded.copy(background = KeyboardBackground.SOLID, imageRevision = "",
                expandedCandidates = rounded.expandedCandidates.copy(density = ExpandedCandidateDensity.COMPACT))
            settings.keyboardAppearance = removed
            click(UiR.string.expanded_candidates_separators)
            val expected = removed.copy(expandedCandidates = removed.expandedCandidates.copy(separators = false))
            assertEquals(expected, SettingsRepository(activity).keyboardAppearance)
        } finally {
            page.pause().stop().destroy()
        }
    }

    private fun View.allViews(): List<View> = listOf(this) + if (this is ViewGroup)
        (0 until childCount).flatMap { getChildAt(it).allViews() } else emptyList()
}
