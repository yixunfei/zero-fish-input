package dev.zeroinput.ime

import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.settings.SettingsCategory
import dev.zeroinput.ime.settings.SettingsScreenView
import dev.zeroinput.languagepack.InstalledLanguagePack
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class SettingsProductUxTest {
    private val graph get() = (Device.context.applicationContext as ZeroInputApplication).graph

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

    private fun screen(activity: MainActivity) =
        descendants(activity.window.decorView).filterIsInstance<SettingsScreenView>().single()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(descendants(view.getChildAt(it))) }
    }

    private fun install(version: String, displayName: String = "Public UX fixture"): InstalledLanguagePack {
        val dictionary = "nihao\t试验词\n".toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(dictionary).joinToString("") { "%02x".format(it) }
        val manifest = """{"formatVersion":1,"id":"product-ux-fixture","displayName":"$displayName",
            "languageTag":"zh","version":"$version","engineId":"fixture",
            "files":[{"path":"dictionary.txt","sha256":"$digest","size":${dictionary.size}}]}"""
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("dictionary.txt"))
            zip.write(dictionary)
            zip.closeEntry()
        }
        return output.toByteArray().inputStream().use(graph.languagePacks::install)
    }
}
