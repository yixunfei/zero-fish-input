package dev.zeroinput.ime.settings

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.management.fixtureImportDocument
import dev.zeroinput.ime.ui.ExpandedCandidateDensity
import dev.zeroinput.ime.ui.CandidateStripView
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardBackground
import dev.zeroinput.ime.ui.KeyboardHeight
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.ime.ui.R as UiR
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class KeyboardAppearanceConcurrencyTest {
    @Test fun candidatePreviewAndSwitchStayInSyncAcrossStyleChangesAndRecreation() {
        val page = Robolectric.buildActivity(KeyboardAppearanceActivity::class.java).setup()
        try {
            var activity = page.get()
            fun views() = activity.window.decorView.allViews()
            fun toggle() = views().filterIsInstance<SwitchMaterial>().single {
                it.text.toString() == activity.getString(UiR.string.expanded_candidates_preview)
            }
            fun action(label: Int) = views().filterIsInstance<CandidateStripView>().single().allViews()
                .single { it.contentDescription == activity.getString(label) && it.visibility == View.VISIBLE }
            fun editRadius() {
                val bar = views().filterIsInstance<SeekBar>().single { it.max == 20 }
                val right = KeyEvent.KEYCODE_DPAD_RIGHT
                assertTrue(bar.onKeyDown(right, KeyEvent(KeyEvent.ACTION_DOWN, right)))
            }
            views().filterIsInstance<MaterialButton>().single {
                it.text.toString() == activity.getString(R.string.appearance_section_keys)
            }.performClick()
            assertFalse(toggle().isChecked)
            action(UiR.string.expand_candidates).performClick()
            assertTrue(toggle().isChecked)
            editRadius()
            assertTrue(toggle().isChecked)
            activity = page.recreate().get()
            assertTrue(toggle().isChecked)
            action(UiR.string.collapse_candidates).performClick()
            assertFalse(toggle().isChecked)
            editRadius()
            activity = page.recreate().get()
            assertFalse(toggle().isChecked)
            toggle().performClick()
            assertTrue(action(UiR.string.collapse_candidates).isEnabled)
            toggle().performClick()
            assertTrue(action(UiR.string.expand_candidates).isEnabled)
        } finally { page.pause().stop().destroy() }
    }

    @Test fun replacingAPendingPreviewDoesNotReportTheOldImageMissing() {
        val page = Robolectric.buildActivity(KeyboardAppearanceActivity::class.java).setup()
        val opened = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val activity = page.get()
            val settings = (activity.application as ZeroInputApplication).graph.settings
            fun click(label: Int) = activity.window.decorView.allViews().filterIsInstance<MaterialButton>()
                .single { it.text.toString() == activity.getString(label) }.performClick()
            click(UiR.string.appearance_background)
            click(UiR.string.appearance_choose_image)
            val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
            val waiting = fixtureImportDocument(byteArrayOf(1)) {
                opened.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            // Trigger the old preview and keep its completion queued until the next import starts.
            settings.keyboardAppearance = KeyboardAppearance(background = KeyboardBackground.IMAGE,
                imageRevision = "00000000-0000-0000-0000-000000000001")
            val dim = activity.window.decorView.allViews().filterIsInstance<SeekBar>().single { it.max == 80 }
            val right = KeyEvent.KEYCODE_DPAD_RIGHT
            assertTrue(dim.onKeyDown(right, KeyEvent(KeyEvent.ACTION_DOWN, right)))
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
                Intent().setData(waiting)))
            assertTrue(opened.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(ShadowToast.showedToast(activity.getString(UiR.string.appearance_image_missing)))
        } finally {
            release.countDown()
            page.pause().stop().destroy()
        }
    }

    @Test fun replacingAnImportOnTheSamePageKeepsTheNewRequestBusy() = checkOverlappingPickers(cancelLast = false)

    @Test fun cancellingAnotherPickerDoesNotRebuildEnabledControlsDuringImport() = checkOverlappingPickers(cancelLast = true)

    private fun checkOverlappingPickers(cancelLast: Boolean) {
        val page = Robolectric.buildActivity(KeyboardAppearanceActivity::class.java).setup()
        val opened = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val activity = page.get()
            fun button(label: Int) = activity.window.decorView.allViews().filterIsInstance<MaterialButton>()
                .single { it.text.toString() == activity.getString(label) }
            button(UiR.string.appearance_background).performClick()
            fun launch(): Int {
                val choose = button(UiR.string.appearance_choose_image)
                assertTrue(choose.isEnabled && choose.performClick())
                return checkNotNull(shadowOf(activity).nextStartedActivityForResult).requestCode
            }
            val first = launch()
            val second = launch()
            val waiting = fixtureImportDocument(byteArrayOf(1)) {
                opened.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            fun deliver(request: Int, uri: Uri) {
                assertTrue(activity.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri)))
            }
            if (cancelLast) {
                deliver(first, waiting)
                assertTrue(activity.activityResultRegistry.dispatchResult(second, Activity.RESULT_CANCELED, null))
            } else {
                deliver(first, Uri.parse("content://missing/first"))
                deliver(second, waiting)
            }
            assertTrue(opened.await(5, TimeUnit.SECONDS))
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            assertFalse(button(UiR.string.appearance_choose_image).isEnabled)
            // Expiring the live request must still release the page even if the provider is blocked.
            main.idleFor(15, TimeUnit.SECONDS)
            assertTrue(button(UiR.string.appearance_choose_image).isEnabled)
        } finally {
            release.countDown()
            page.pause().stop().destroy()
        }
    }

    @Test fun firstImageCancellationKeepsTheLatestBackgroundAndMatchingSelection() {
        val page = Robolectric.buildActivity(KeyboardAppearanceActivity::class.java).setup()
        try {
            var activity = page.get()
            val settings = (activity.application as ZeroInputApplication).graph.settings
            fun button(label: Int) = activity.window.decorView.allViews().filterIsInstance<MaterialButton>()
                .single { it.text.toString() == activity.getString(label) }
            button(UiR.string.appearance_background).performClick()
            for (mode in KeyboardBackground.entries.filterNot { it == KeyboardBackground.IMAGE }) {
                button(mode.label).performClick()
                val saved = settings.keyboardAppearance
                assertEquals(mode, saved.background)
                button(KeyboardBackground.IMAGE.label).performClick()
                val picker = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
                assertEquals(saved, settings.keyboardAppearance)
                activity = page.recreate().get()
                assertTrue(button(mode.label).isChecked)
                val external = saved.copy(backgroundOpacity = saved.backgroundOpacity - 1)
                settings.keyboardAppearance = external
                assertTrue(activity.activityResultRegistry.dispatchResult(picker.requestCode, Activity.RESULT_CANCELED, null))
                assertEquals(external, settings.keyboardAppearance)
                assertTrue(button(mode.label).isChecked)
                assertFalse(button(KeyboardBackground.IMAGE.label).isChecked)
            }
        } finally { page.pause().stop().destroy() }
    }

    @Test fun failedBackgroundCanRetryOncePerApplyAndOnlyLivePixelsAreReused() {
        val page = Robolectric.buildActivity(KeyboardAppearanceActivity::class.java).setup()
        val first = ZeroInputView(page.get())
        val second = ZeroInputView(page.get())
        val callbacks = mutableListOf<(Bitmap?) -> Unit>()
        val binding = KeyboardAppearanceBinding { _, callback -> callbacks += callback; AutoCloseable {} }
        val appearance = KeyboardAppearance(background = KeyboardBackground.IMAGE,
            imageRevision = "00000000-0000-0000-0000-000000000001")
        val outcomes = mutableListOf<Boolean>()
        fun apply(view: ZeroInputView) = binding.apply(view, appearance) { outcomes += it }
        try {
            apply(first)
            callbacks.single()(null)
            assertEquals(listOf(false), outcomes)
            apply(first)
            apply(second)
            assertEquals(2, callbacks.size)
            val late = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            callbacks.first()(late)
            assertTrue(late.isRecycled)
            val fresh = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            callbacks.last()(fresh)
            apply(second)
            assertEquals(2, callbacks.size)
            assertEquals(listOf(false, true, true), outcomes)
            assertFalse(fresh.isRecycled)
            binding.close()
            assertTrue(fresh.isRecycled)
        } finally {
            binding.close()
            first.release()
            second.release()
            page.pause().stop().destroy()
        }
    }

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
            val published = original.copy(background = KeyboardBackground.IMAGE, height = KeyboardHeight.COMFORTABLE,
                imageRevision = "00000000-0000-0000-0000-000000000001", keySpacing = 5)
            settings.keyboardAppearance = published
            assertTrue(radius.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
            val rounded = published.copy(cornerRadius = original.cornerRadius + 1)
            assertEquals(rounded, SettingsRepository(activity).keyboardAppearance)
            val controls = activity.window.decorView.allViews()
            val spacing = controls.filterIsInstance<SeekBar>().single { it.max == 6 }
            assertEquals(5, spacing.progress)
            assertEquals(activity.getString(UiR.string.appearance_spacing, 5), spacing.contentDescription)
            assertTrue(controls.filterIsInstance<MaterialButton>().single {
                it.text.toString() == activity.getString(KeyboardHeight.COMFORTABLE.label)
            }.isChecked)
            val preview = controls.filterIsInstance<KeyboardPanel>().single()
            assertEquals((60 * preview.resources.displayMetrics.density).toInt(), preview.getChildAt(0).layoutParams.height)

            click(UiR.string.expanded_candidates_heading)
            val removed = rounded.copy(background = KeyboardBackground.SOLID, imageRevision = "",
                expandedCandidates = rounded.expandedCandidates.copy(density = ExpandedCandidateDensity.COMPACT))
            settings.keyboardAppearance = removed
            click(UiR.string.expanded_candidates_separators)
            val expected = removed.copy(expandedCandidates = removed.expandedCandidates.copy(separators = false))
            assertEquals(expected, SettingsRepository(activity).keyboardAppearance)
            assertTrue(activity.window.decorView.allViews().filterIsInstance<MaterialButton>().single {
                it.text.toString() == activity.getString(ExpandedCandidateDensity.COMPACT.label)
            }.isChecked)
        } finally {
            page.pause().stop().destroy()
        }
    }

    private fun View.allViews(): List<View> = listOf(this) + if (this is ViewGroup)
        (0 until childCount).flatMap { getChildAt(it).allViews() } else emptyList()
}
