package dev.zeroinput.ime.settings

import android.app.Application
import android.view.inputmethod.InputMethodSubtype
import dev.zeroinput.engine.api.InputLanguage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class LanguageSelectionSettingsTest {
    @Test fun aDifferentSystemLanguageRequiresSwitchingBeforeSelectingThePack() {
        val settings = SettingsRepository(RuntimeEnvironment.getApplication())
        for ((language, tag) in listOf(InputLanguage.CHINESE to "zh-CN", InputLanguage.ENGLISH to "en-US")) {
            val other = InputLanguage.entries.single { it != language }
            val subtype = InputMethodSubtype.InputMethodSubtypeBuilder().setLanguageTag(tag).build()
            settings.selectLanguage(language, "original@1")
            assertFalse(settings.selectCompatibleLanguage(other, "foreign@1", subtype))
            assertEquals(language, settings.lastLanguage)
            assertEquals("original@1", settings.lastLanguagePackKey)
            assertTrue(settings.selectCompatibleLanguage(language, "replacement@1", subtype))
            assertEquals(language, settings.lastLanguage)
            assertEquals("replacement@1", settings.lastLanguagePackKey)
        }
    }

    @Test fun aMissingSubtypeLeavesTheChoiceToTheSavedLanguage() {
        val settings = SettingsRepository(RuntimeEnvironment.getApplication())
        settings.selectBuiltInLanguage(InputLanguage.CHINESE)
        assertTrue(settings.selectCompatibleLanguage(InputLanguage.ENGLISH, "english@1", null))
        assertEquals(InputLanguage.ENGLISH, settings.lastLanguage)
        assertEquals("english@1", settings.lastLanguagePackKey)
    }

    @Test fun builtInChineseKeepsTheEnglishPackUntilTheSystemLanguageChanges() {
        val settings = SettingsRepository(RuntimeEnvironment.getApplication())
        val english = InputMethodSubtype.InputMethodSubtypeBuilder().setLanguageTag("en-US").build()
        val chinese = InputMethodSubtype.InputMethodSubtypeBuilder().setLanguageTag("zh-CN").build()
        settings.selectLanguage(InputLanguage.ENGLISH, "english@1")
        assertFalse(settings.selectCompatibleLanguage(InputLanguage.CHINESE, null, english))
        val reopened = SettingsRepository(RuntimeEnvironment.getApplication())
        assertEquals(InputLanguage.ENGLISH, reopened.lastLanguage)
        assertEquals("english@1", reopened.lastLanguagePackKey)
        assertTrue(settings.selectCompatibleLanguage(InputLanguage.CHINESE, null, chinese))
        assertEquals(InputLanguage.CHINESE, reopened.lastLanguage)
        assertNull(reopened.lastLanguagePackKey)
    }

    @Test fun everyNotificationSeesTheNewLanguageAndClearedPackageTogether() {
        val settings = SettingsRepository(RuntimeEnvironment.getApplication())
        settings.lastLanguage = InputLanguage.CHINESE
        settings.lastLanguagePackKey = "public-fixture@1"
        val observed = mutableListOf<Pair<InputLanguage, String?>>()
        settings.addChangeListener { observed += settings.lastLanguage to settings.lastLanguagePackKey }.use {
            settings.selectBuiltInLanguage(InputLanguage.ENGLISH)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertTrue(observed.isNotEmpty())
        assertTrue(observed.all { it.first == InputLanguage.ENGLISH && it.second == null })
    }

    @Test fun everyNotificationSeesTheNewLanguageAndPackageTogether() {
        val settings = SettingsRepository(RuntimeEnvironment.getApplication())
        settings.selectBuiltInLanguage(InputLanguage.CHINESE)
        val observed = mutableListOf<Pair<InputLanguage, String?>>()
        settings.addChangeListener { observed += settings.lastLanguage to settings.lastLanguagePackKey }.use {
            settings.selectLanguage(InputLanguage.ENGLISH, "public-fixture@1")
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertTrue(observed.isNotEmpty())
        assertTrue(observed.all { it == (InputLanguage.ENGLISH to "public-fixture@1") })
    }
}
