package dev.zeroinput.ime.settings

import android.app.Application
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.LocaleManagerCompat
import androidx.core.os.LocaleListCompat
import dev.zeroinput.ime.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], application = Application::class)
class InterfaceLanguageTest {
    @Test fun explicitLanguageAndFollowSystemReachTheLocaleStoreOnBothSidesOfAndroid13() {
        val host = Robolectric.buildActivity(AppCompatActivity::class.java)
        host.get().setTheme(R.style.Theme_ZeroInput)
        host.setup()
        val previous = AppCompatDelegate.getApplicationLocales()
        try {
            for (tag in listOf("en", "zh", "")) {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
                // Attaching the next activity synchronizes any queued AppCompat storage update.
                val next = Robolectric.buildActivity(AppCompatActivity::class.java)
                next.get().setTheme(R.style.Theme_ZeroInput)
                next.setup()
                try {
                    // This reads the private file on older releases, independently of the delegate's cache.
                    assertEquals(tag, LocaleManagerCompat.getApplicationLocales(next.get()).toLanguageTags())
                } finally { next.pause().stop().destroy() }
            }
        } finally {
            AppCompatDelegate.setApplicationLocales(previous)
            host.pause().stop().destroy()
        }
    }
}
