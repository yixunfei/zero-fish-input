package dev.zeroinput.ime

import android.app.Activity
import android.app.Instrumentation
import android.app.LocaleManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.input.languageForSubtype
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.settings.SettingsCategory
import dev.zeroinput.ime.settings.SettingsDeletion
import dev.zeroinput.ime.settings.SettingsScreenView
import dev.zeroinput.ime.settings.UserDictionaryActivity
import dev.zeroinput.ime.testing.languagePackArchive
import dev.zeroinput.ime.testing.PickerDocumentFixture
import dev.zeroinput.languagepack.InstalledLanguagePack
import dev.zeroinput.userdata.ExpressionException
import dev.zeroinput.userdata.UserDictionaryException
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class SettingsProductUxTest {
    private val graph get() = (Device.context.applicationContext as ZeroInputApplication).graph

    @Test fun clearingPersonalizationRetiresTheOpenPhraseAndSearchWithoutStoppingThePage() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicProductUx") == "true")
        assumeTrue(graph.userLexicon.list().isEmpty() && graph.expressions.read().custom.isEmpty())
        val term = graph.userLexicon.addPhrase("public", "public fixture", InputLanguage.ENGLISH)
        try {
            ActivityScenario.launch(UserDictionaryActivity::class.java).use { scenario ->
                lateinit var root: View
                lateinit var search: EditText
                lateinit var row: TextView
                lateinit var fields: List<EditText>
                scenario.onActivity { activity ->
                    root = activity.window.decorView
                    search = descendants(root).filterIsInstance<EditText>().single()
                    search.setText(term.shortcut)
                }
                fun waitForText(value: String) = Device.await {
                    var found = false
                    scenario.onActivity { found = hasText(root, value) }
                    found
                }
                waitForText(term.value)
                scenario.onActivity {
                    row = descendants(root).filterIsInstance<TextView>().first { it.text == term.value }
                    assertTrue((row.parent as View).performClick())
                }
                Device.instrumentation.waitForIdleSync()
                scenario.onActivity {
                    fields = descendants(checkNotNull(dialog())).filterIsInstance<EditText>().toList()
                    assertEquals(3, fields.size)
                    fields[1].setText("unsaved fixture")
                }
                graph.clearPersonalizationData()
                Device.instrumentation.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(search.text.isEmpty())
                    assertTrue(row.text.isEmpty())
                    assertNull(dialog())
                    assertTrue(fields.all { it.text.isEmpty() })
                }
                waitForText(root.context.getString(R.string.user_dictionary_empty))
                val fresh = graph.userLexicon.addPhrase("fresh", "new fixture", InputLanguage.ENGLISH)
                try {
                    scenario.onActivity { search.setText(fresh.shortcut) }
                    waitForText(fresh.value)
                } finally { graph.userLexicon.remove(fresh) }
            }
        } finally { graph.userLexicon.remove(term) }
    }

    @Test fun bothLocalesWarnBeforeClearingAndOnlyConfirmationInvalidatesTheOldFiles() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicProductUx") == "true")
        assumeTrue(graph.userLexicon.list().isEmpty() && graph.expressions.read().custom.isEmpty())
        val originalLocale = currentLocales()
        val term = graph.userLexicon.addPhrase("public", "public fixture", InputLanguage.ENGLISH)
        val expression = graph.expressions.save(null, "(public-fixture)", "Public fixture", "", "happy")
        val lexiconFile = exportFile("public-lexicon-", graph.userLexicon.exportEncrypted())
        val expressionFile = exportFile("public-kaomoji-", graph.expressions.exportEncrypted())
        val completed = ArrayBlockingQueue<Boolean>(1)
        try {
            reviewClearIn("zh-CN", "无法再导入") { dialog ->
                dialog.findViewById<View>(android.R.id.button2).performClick()
            }
            assertEquals(1, readFile(lexiconFile) { graph.userLexicon.importEncrypted(it, replace = false) })
            assertEquals(1, readFile(expressionFile) { graph.expressions.importEncrypted(it) })
            var observation: AutoCloseable? = null
            try {
                reviewClearIn("en", "previously exported dictionary or kaomoji") { dialog ->
                    observation = graph.settingsDeletions.observe { result ->
                        if (result.kind == SettingsDeletion.PERSONALIZATION) completed.offer(result.success)
                    }
                    dialog.findViewById<View>(android.R.id.button1).performClick()
                }
                assertEquals(true, completed.poll(12, TimeUnit.SECONDS))
            } finally { observation?.close() }
            assertTrue(lexiconFile.length() > 0 && expressionFile.length() > 0)
            assertThrows(UserDictionaryException::class.java) {
                readFile(lexiconFile) { graph.userLexicon.importEncrypted(it, replace = false) }
            }
            assertThrows(ExpressionException::class.java) {
                readFile(expressionFile) { graph.expressions.importEncrypted(it) }
            }
            val replacement = graph.userLexicon.addPhrase("next", "new public fixture", InputLanguage.ENGLISH)
            assertEquals(replacement, graph.userLexicon.list().single())
            graph.userLexicon.remove(replacement)
        } finally {
            setLocales(originalLocale)
            graph.userLexicon.remove(term)
            if (expression in graph.expressions.read().custom) graph.expressions.remove(expression)
            lexiconFile.delete()
            expressionFile.delete()
        }
    }

    @Test fun sameKeyLanguageChangeClearsOnlyThePackAndAllowsExplicitReselection() {
        val previous = graph.settings.lastLanguage to graph.settings.lastLanguagePackKey
        val version = "language-${java.util.UUID.randomUUID()}"
        val first = install(version)
        try {
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(InputLanguage.CHINESE, first.key)
            val replacement = languagePackArchive(version, "English fixture", "hello\thello\n".toByteArray(), "en")
                .inputStream().use(graph.languagePacks::install)
            assertEquals(first.key, replacement.key)
            graph.refreshLanguagePacks()
            assertTrue(graph.languagePackRegistry.contains(first.key))
            assertNull(graph.settings.lastLanguagePackKey)
            assertEquals(InputLanguage.CHINESE, graph.settings.lastLanguage)
            graph.refreshLanguagePacks()
            assertNull(graph.settings.lastLanguagePackKey)
            graph.settings.selectLanguage(InputLanguage.ENGLISH, replacement.key)
            graph.refreshLanguagePacks()
            assertEquals(replacement.key, graph.settings.lastLanguagePackKey)
        } finally {
            graph.languagePacks.removeByKey(first.key)
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(previous.first, previous.second)
        }
    }

    @Test fun cancelledDiscoveryKeepsTheSelectedPackAndSettingsListOnTheSameRevision() {
        val originalLanguage = graph.settings.lastLanguage
        val originalKey = graph.settings.lastLanguagePackKey
        val version = "scan-${java.util.UUID.randomUUID()}"
        val first = install(version)
        var current = first
        try {
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(InputLanguage.CHINESE, first.key)
            val revision = graph.languagePackRegistry.revision(first.key)
            assertTrue(revision > 0)
            current = install(version, "Replacement fixture")
            Thread.currentThread().interrupt()
            try {
                graph.refreshLanguagePacks()
            } finally { Thread.interrupted() }
            assertEquals(first.key, graph.settings.lastLanguagePackKey)
            assertEquals(revision, graph.languagePackRegistry.revision(first.key))
            assertTrue(graph.installedLanguagePacks().any { it.manifest == first.manifest })
            graph.refreshLanguagePacks()
            assertTrue(graph.languagePackRegistry.revision(first.key) > revision)
            assertTrue(graph.installedLanguagePacks().any { it.manifest == current.manifest })
            assertEquals(first.key, graph.settings.lastLanguagePackKey)
        } finally {
            graph.languagePacks.remove(current)
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(originalLanguage, originalKey)
        }
    }

    @Test fun removalNamesTheVersionAndSelectedFallbackAndDropsADisappearedTarget() {
        val originalLanguage = graph.settings.lastLanguage
        val originalKey = graph.settings.lastLanguagePackKey
        val first = install("1")
        val second = install("2")
        try {
            graph.refreshLanguagePacks()
            assertTrue(graph.languagePackRegistry.contains(second.key))
            graph.settings.selectLanguage(InputLanguage.CHINESE, second.key)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    screen(activity).navigateTo(SettingsCategory.DICTIONARIES)
                    val dialog = openRemoval(activity, "2")
                    assertTrue(hasText(dialog, activity.getString(R.string.language_pack_remove_title, "Public UX fixture", "2")))
                    val message = dialog.findViewById<TextView>(android.R.id.message).text
                    assertEquals(second.key, graph.settings.lastLanguagePackKey)
                    assertTrue(message.toString(), message.contains(activity.getString(R.string.language_pack_remove_chinese_fallback)))
                    dialog.findViewById<View>(android.R.id.button2).performClick()
                }
                assertTrue(listOf(first, second).all { pack -> graph.installedLanguagePacks().any { it.key == pack.key } })
                assertEquals(second.key, graph.settings.lastLanguagePackKey)
                scenario.onActivity { activity -> openRemoval(activity, "2").findViewById<View>(android.R.id.button1).performClick() }
                Device.await("Only the confirmed version should be removed") {
                    graph.settings.lastLanguagePackKey == null &&
                        graph.installedLanguagePacks().none { it.key == second.key } &&
                        graph.installedLanguagePacks().any { it.key == first.key }
                }
                assertEquals(InputLanguage.CHINESE, graph.settings.lastLanguage)
                graph.createImmediateEngine(graph.settings.lastLanguage).use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    "nihao".forEach { engine.handle(EngineKey.Character(it.toString())) }
                    assertTrue(engine.snapshot.candidates.any { it.text == "你好" })
                }
                scenario.onActivity { activity -> openRemoval(activity, "1") }
                assertTrue(graph.languagePacks.remove(first))
                graph.refreshLanguagePacks()
                Device.await("The disappeared version must dismiss its dialog") {
                    var dismissed = false
                    scenario.onActivity { dismissed = dialog() == null }
                    dismissed
                }
            }
        } finally {
            graph.languagePacks.remove(first)
            graph.languagePacks.remove(second)
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(originalLanguage, originalKey)
        }
    }

    @Test fun pickerReplacementStaysDisabledUntilTheNewSwitchIsEnabled() {
        val version = "picker-${java.util.UUID.randomUUID()}"
        val original = install(version)
        val source = PickerDocumentFixture(Device.context.contentResolver, "zip")
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(source.uri))
            }
        }
        Device.instrumentation.addMonitor(monitor)
        try {
            assertTrue(graph.languagePacks.setEnabled(original, false))
            graph.refreshLanguagePacks()
            val label = "Picker fixture"
            source.writeBytes(languagePackArchive(version, label, "更新词"))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    screen(activity).navigateTo(SettingsCategory.DICTIONARIES)
                    val button = descendants(activity.window.decorView).filterIsInstance<TextView>()
                        .single { it.text == activity.getString(R.string.setting_import_pack) }
                    assertTrue(button.performClick())
                }
                Device.await("The picker replacement must remain disabled") {
                    graph.installedLanguagePacks().any {
                        it.key == original.key && it.manifest.displayName == label && !it.enabled
                    }
                }
                assertFalse(graph.languagePackRegistry.contains(original.key))
                Device.await("Settings must display the disabled replacement") {
                    var ready = false
                    scenario.onActivity { activity ->
                        ready = descendants(activity.window.decorView).filterIsInstance<MaterialSwitch>()
                            .any { it.text == label && !it.isChecked }
                    }
                    ready
                }
                scenario.onActivity { activity ->
                    descendants(activity.window.decorView).filterIsInstance<MaterialSwitch>()
                        .single { it.text == label }.performClick()
                }
                Device.await("The updated pack must become available") { graph.languagePackRegistry.contains(original.key) }
                checkNotNull(graph.languagePackRegistry.create(original.key)).use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    "nihao".forEach { engine.handle(EngineKey.Character(it.toString())) }
                    assertTrue(engine.snapshot.candidates.single().text == "更新词")
                }
            }
        } finally {
            Device.instrumentation.removeMonitor(monitor)
            source.close()
            graph.languagePacks.removeByKey(original.key)
            graph.refreshLanguagePacks()
        }
    }

    @Test fun onlyAConflictingZeroInputSubtypeAsksForASwitchBeforeUsingThePack() {
        val previous = graph.settings.lastLanguage to graph.settings.lastLanguagePackKey
        val current = Settings.Secure.getString(Device.context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val ours = ComponentName.unflattenFromString(current.orEmpty()) == ComponentName(Device.context, ZeroInputService::class.java)
        val active = languageForSubtype(Device.context.getSystemService(InputMethodManager::class.java).currentInputMethodSubtype)
        val target = if (active == InputLanguage.ENGLISH) InputLanguage.CHINESE else InputLanguage.ENGLISH
        val tag = if (target == InputLanguage.ENGLISH) "en" else "zh"
        val pack = languagePackArchive(java.util.UUID.randomUUID().toString(), "Switch fixture",
            "nihao\tpublic\n".toByteArray(), tag).inputStream().use(graph.languagePacks::install)
        try {
            graph.refreshLanguagePacks()
            graph.settings.selectBuiltInLanguage(active ?: InputLanguage.CHINESE)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    screen(activity).navigateTo(SettingsCategory.DICTIONARIES)
                    assertTrue(useButton(activity, pack).performClick())
                    if (ours && active != null) {
                        val prompt = checkNotNull(dialog())
                        val name = if (target == InputLanguage.ENGLISH) R.string.subtype_english else R.string.subtype_chinese
                        assertTrue(hasText(prompt, activity.getString(R.string.language_pack_switch_first,
                            activity.getString(name), activity.getString(R.string.language_pack_use))))
                        prompt.findViewById<View>(android.R.id.button2).performClick()
                        assertEquals(active, graph.settings.lastLanguage)
                        assertNull(graph.settings.lastLanguagePackKey)
                    } else {
                        assertNull(dialog())
                        assertEquals(target, graph.settings.lastLanguage)
                        assertEquals(pack.key, graph.settings.lastLanguagePackKey)
                    }
                }
            }
        } finally {
            graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(previous.first, previous.second)
        }
    }

    @Test fun returningFromPracticeToDictionariesRefreshesTheSelectedPackWithoutRestart() {
        val previous = graph.settings.lastLanguage to graph.settings.lastLanguagePackKey
        val pack = install(java.util.UUID.randomUUID().toString())
        try {
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(InputLanguage.CHINESE, pack.key)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val settings = screen(activity)
                    settings.navigateTo(SettingsCategory.DICTIONARIES)
                    assertTrue(hasText(settings, activity.getString(R.string.language_pack_in_use)))
                    settings.navigateTo(SettingsCategory.HOME)
                    // The practice keyboard uses this same atomic selection when changing languages.
                    graph.settings.selectBuiltInLanguage(InputLanguage.ENGLISH)
                    settings.navigateTo(SettingsCategory.DICTIONARIES)
                    assertTrue(useButton(activity, pack).isEnabled)
                    assertFalse(hasText(settings, activity.getString(R.string.language_pack_in_use)))
                }
            }
        } finally {
            graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(previous.first, previous.second)
        }
    }

    @Test fun oldUseButtonCannotSelectDifferentContentsUnderTheSameNameAndVersion() =
        withReplacedRow { scenario, originalUse, _, replacement ->
            scenario.onActivity { originalUse.performClick() }
            assertNull(graph.settings.lastLanguagePackKey)
            graph.refreshLanguagePacks()
            scenario.onActivity { activity ->
                originalUse.performClick()
                assertNull(graph.settings.lastLanguagePackKey)
                useButton(activity, replacement).performClick()
                assertEquals(replacement.key, graph.settings.lastLanguagePackKey)
            }
        }

    @Test fun oldRemoveButtonCannotOpenConfirmationForReplacementContents() =
        withReplacedRow { scenario, _, originalRemove, replacement ->
            graph.refreshLanguagePacks()
            scenario.onActivity { activity ->
                originalRemove.performClick()
                assertNull(dialog())
                openRemoval(activity, replacement.manifest.version).findViewById<View>(android.R.id.button2).performClick()
            }
            assertInstalled(replacement)
        }

    private fun assertInstalled(expected: InstalledLanguagePack) {
        val stored = graph.languagePacks.listInstalled().singleOrNull { it.key == expected.key }
        assertNotNull("The displayed language pack was removed", stored)
        checkNotNull(stored)
        assertTrue("The verified dictionary changed", stored.manifest == expected.manifest)
        assertEquals(expected.enabled, stored.enabled)
        assertTrue("Dictionary location changed", java.nio.file.Files.isSameFile(
            expected.directory.toPath(), stored.directory.toPath()))
    }

    private fun useButton(activity: MainActivity, pack: InstalledLanguagePack): View {
        val label = activity.getString(R.string.language_pack_remove_action, pack.manifest.displayName, pack.manifest.version)
        val remove = descendants(activity.window.decorView).single { it.contentDescription == label }
        return descendants(remove.parent as View).filterIsInstance<TextView>()
            .single { it.text == activity.getString(R.string.language_pack_use) }
    }

    private fun withReplacedRow(check: (ActivityScenario<MainActivity>, View, View, InstalledLanguagePack) -> Unit) {
        val language = graph.settings.lastLanguage
        val key = graph.settings.lastLanguagePackKey
        // Keep the system language fixed so only the verified contents distinguish these rows.
        val subtype = Device.context.getSystemService(InputMethodManager::class.java).currentInputMethodSubtype
        val activeLanguage = languageForSubtype(subtype) ?: InputLanguage.CHINESE
        val tag = if (activeLanguage == InputLanguage.ENGLISH) "en" else "zh"
        fun installRow(value: String) = languagePackArchive("row", "Public UX fixture", "nihao\t$value\n".toByteArray(), tag)
            .inputStream().use(graph.languagePacks::install)
        val original = installRow("first")
        try {
            graph.settings.selectBuiltInLanguage(activeLanguage)
            graph.refreshLanguagePacks()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var use: View
                lateinit var remove: View
                scenario.onActivity { activity ->
                    screen(activity).navigateTo(SettingsCategory.DICTIONARIES)
                    use = useButton(activity, original)
                    val label = activity.getString(R.string.language_pack_remove_action, original.manifest.displayName, "row")
                    remove = descendants(activity.window.decorView).single { it.contentDescription == label }
                }
                val replacement = installRow("replacement")
                assertEquals(original.key, replacement.key)
                assertNotEquals(original.manifest, replacement.manifest)
                check(scenario, use, remove, replacement)
            }
        } finally {
            graph.languagePacks.removeByKey(original.key)
            graph.refreshLanguagePacks()
            graph.settings.selectLanguage(language, key)
        }
    }

    @Test fun retiredConfirmationCannotRemoveThePackAfterOpeningAnotherDialog() {
        val pack = install("dialog")
        try {
            graph.refreshLanguagePacks()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var toggle: MaterialSwitch
                scenario.onActivity { activity ->
                    screen(activity).navigateTo(SettingsCategory.DICTIONARIES)
                    toggle = descendants(activity.window.decorView).filterIsInstance<MaterialSwitch>()
                        .single { it.text == pack.manifest.displayName }
                    val old = openRemoval(activity, "dialog").findViewById<View>(android.R.id.button1)
                    openRemoval(activity, "dialog")
                    old.performClick()
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                assertInstalled(pack)
                scenario.onActivity {
                    checkNotNull(dialog()).findViewById<View>(android.R.id.button2).performClick()
                    // The switch runs on the same serial worker, after any queued removal.
                    toggle.performClick()
                }
                Device.await("A fresh switch should disable the pack without removing it") {
                    graph.installedLanguagePacks().none { it.key == pack.key && it.enabled }
                }
                assertInstalled(pack.copy(enabled = false))
            }
        } finally {
            graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
        }
    }

    @Test fun displayedSwitchCannotDisableAPackReplacedBeforeTheClick() {
        val original = install("toggle")
        var installed = original
        try {
            graph.refreshLanguagePacks()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var toggle: MaterialSwitch
                scenario.onActivity { activity ->
                    screen(activity).navigateTo(SettingsCategory.DICTIONARIES)
                    toggle = descendants(activity.window.decorView)
                        .filterIsInstance<MaterialSwitch>()
                        .single { it.text == original.manifest.displayName }
                }
                installed = install("toggle", "Replacement fixture")
                scenario.onActivity { toggle.performClick() }
                Device.await("Refresh must publish the replacement after the toggle") {
                    graph.installedLanguagePacks().any { it.manifest == installed.manifest }
                }
                assertTrue(graph.languagePacks.listInstalled().single { it.key == installed.key }.enabled)
                var replacementToggle: MaterialSwitch? = null
                Device.await("Settings must show the replacement switch") {
                    scenario.onActivity { activity ->
                        replacementToggle = descendants(activity.window.decorView).filterIsInstance<MaterialSwitch>()
                            .singleOrNull { it.text == installed.manifest.displayName && it.isChecked }
                    }
                    replacementToggle != null
                }
                scenario.onActivity { checkNotNull(replacementToggle).performClick() }
                Device.await("The replacement's own switch must disable it") {
                    graph.installedLanguagePacks().any { it.manifest == installed.manifest && !it.enabled }
                }
            }
        } finally {
            graph.languagePacks.remove(installed)
            graph.refreshLanguagePacks()
        }
    }

    private fun reviewClearIn(locale: String, warning: String, action: (View) -> Unit) {
        setLocales(locale)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                screen(activity).navigateTo(SettingsCategory.PRIVACY)
                val label = activity.getString(R.string.clear_personal_data)
                descendants(activity.window.decorView).filterIsInstance<TextView>().single { it.text == label }.performClick()
                val window = checkNotNull(dialog())
                val message = window.findViewById<TextView>(android.R.id.message).text
                assertEquals(locale.substringBefore('-'), activity.resources.configuration.locales[0].language)
                assertTrue(message.toString(), message.contains(warning))
                assertEquals(label, window.findViewById<TextView>(android.R.id.button1).text.toString())
                action(window)
            }
        }
    }

    private fun currentLocales(): String = if (Build.VERSION.SDK_INT >= 33) {
        Device.context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
    } else AppCompatDelegate.getApplicationLocales().toLanguageTags()

    private fun setLocales(tags: String) = Device.onMain {
        if (Build.VERSION.SDK_INT >= 33) {
            Device.context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tags)
        } else AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags))
    }

    private fun openRemoval(activity: MainActivity, version: String): View {
        val label = activity.getString(R.string.language_pack_remove_action, "Public UX fixture", version)
        descendants(activity.window.decorView).single { it.contentDescription == label }.performClick()
        return checkNotNull(dialog())
    }

    private fun screen(activity: MainActivity) =
        descendants(activity.window.decorView).filterIsInstance<SettingsScreenView>().single()

    private fun dialog(): View? = WindowInspector.getGlobalWindowViews().singleOrNull {
        it.findViewById<View>(android.R.id.button1) != null && it.isShown
    }

    private fun hasText(root: View, label: String) =
        descendants(root).filterIsInstance<TextView>().any { it.text.toString() == label }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(descendants(view.getChildAt(it))) }
    }

    private fun exportFile(prefix: String, ciphertext: ByteArray): File =
        try { File.createTempFile(prefix, ".bin", Device.context.cacheDir).apply { writeBytes(ciphertext) } }
        finally { ciphertext.fill(0) }

    private fun <T> readFile(file: File, read: (ByteArray) -> T): T {
        val ciphertext = file.readBytes()
        return try { read(ciphertext) } finally { ciphertext.fill(0) }
    }

    private fun install(version: String, displayName: String = "Public UX fixture"): InstalledLanguagePack =
        languagePackArchive(version, displayName, "试验词").inputStream().use(graph.languagePacks::install)
}
