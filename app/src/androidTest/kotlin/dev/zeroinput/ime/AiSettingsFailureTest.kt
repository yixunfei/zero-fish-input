package dev.zeroinput.ime

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import android.widget.AdapterView
import android.view.WindowManager
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.material.materialswitch.MaterialSwitch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.settings.SettingsCategory
import dev.zeroinput.ime.settings.SettingsScreenView
import dev.zeroinput.userdata.AiConfiguration
import dev.zeroinput.userdata.AiProviderProfile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AiSettingsFailureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val graph get() = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph

    @Test fun rejectedInitialReadRetriesInPlaceWithoutChangingStoredSettings() =
        rejectedInitialRead(direct = false)

    @Test fun directConfigurationRequestShowsRetryAndOnlyOpensWhileStillOnAiSettings() {
        rejectedInitialRead(direct = true)
        rejectedInitialRead(direct = true, leave = true)
    }

    private fun rejectedInitialRead(direct: Boolean, leave: Boolean = false) {
        val original = graph.aiConfiguration.read()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val drained = CountDownLatch(1)
        var owner: MainActivity? = null
        try {
            graph.aiPersistenceExecutor.execute { entered.countDown(); release.await(30, TimeUnit.SECONDS) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            graph.aiPersistenceExecutor.execute {}
            graph.aiPersistenceExecutor.execute { drained.countDown() }
            val screen = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_AI_SETTINGS, direct)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            owner = screen
            fun visible(label: Int) = views(screen.window.decorView).filterIsInstance<TextView>().singleOrNull {
                it.isShown && it.text.toString() == screen.getString(label)
            }
            val settings = onMain { views(screen.window.decorView).filterIsInstance<SettingsScreenView>().single() }
            onMain {
                if (!direct) settings.navigateTo(SettingsCategory.AI)
                assertEquals(SettingsCategory.AI, settings.category)
            }
            await { visible(R.string.ai_configuration_unavailable) != null }
            onMain { assertFalse(checkNotNull(visible(R.string.ai_settings)).isEnabled) }
            release.countDown()
            assertTrue(drained.await(5, TimeUnit.SECONDS))
            onMain {
                if (leave) {
                    settings.navigateTo(SettingsCategory.HOME)
                    settings.navigateTo(SettingsCategory.AI)
                }
                checkNotNull(visible(R.string.ai_library_retry)).performClick()
            }
            await { visible(R.string.ai_settings)?.isEnabled == true && visible(R.string.ai_library_retry) == null }
            instrumentation.waitForIdleSync()
            onMain {
                val opened = foreground().filterIsInstance<TextView>().any {
                    it.id == android.R.id.button1 && it.text.toString() == screen.getString(R.string.ai_add_provider)
                }
                assertEquals(direct && !leave, opened)
            }
            assertEquals(original, graph.aiConfiguration.read())
        } finally {
            release.countDown()
            owner?.let { onMain { it.finish() }; await { it.isDestroyed } }
        }
    }

    @Test fun rejectedSaveCanReloadPersistedProvidersWithoutReenablingNetwork() {
        val original = graph.aiConfiguration.read()
        val profile = AiProviderProfile("fixture", "Fixture", "https://provider.example/fixture",
            "public-fixture-key", listOf("fixture-model"), "fixture-model")
        val fixture = AiConfiguration(enabled = true, networkAllowed = true,
            providers = listOf(profile), selectedProviderId = profile.id)
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val drained = CountDownLatch(1)
        var activity: MainActivity? = null
        try {
            saveConfiguration(fixture)
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val screen = activity
            openSettings(screen)
            graph.aiPersistenceExecutor.execute { entered.countDown(); release.await() }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            graph.aiPersistenceExecutor.execute {}
            graph.aiPersistenceExecutor.execute { drained.countDown() }
            onMain {
                field(R.string.ai_endpoint_hint).setText("https://provider.example/unsaved")
                dialogSave().performClick()
            }
            assertNull(graph.aiConfigurationSnapshot())
            assertEquals(fixture, graph.aiConfiguration.read())
            await { foreground().filterIsInstance<TextView>().any {
                it.isShown && it.text == screen.getString(R.string.ai_configuration_unavailable)
            } }
            release.countDown()
            assertTrue(drained.await(5, TimeUnit.SECONDS))
            onMain {
                foreground().filterIsInstance<TextView>().single {
                    it.id == android.R.id.button1 && it.text.toString() == screen.getString(R.string.ai_library_retry)
                }.performClick()
            }
            await { fieldOrNull(R.string.ai_endpoint_hint)?.isEnabled == true }
            onMain {
                assertEquals("https://provider.example/unsaved", field(R.string.ai_endpoint_hint).text.toString())
            }
            assertEquals(fixture, graph.aiConfiguration.read())
            assertNull(graph.aiConfigurationSnapshot())
            onMain { screen.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
            await { ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(screen) == Stage.STOPPED }
            instrumentation.targetContext.startActivity(Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            await { ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(screen) == Stage.RESUMED }
            openSettings(screen)
            assertNull(graph.aiConfigurationSnapshot())
            onMain {
                assertEquals(profile.endpoint, field(R.string.ai_endpoint_hint).text.toString())
                assertEquals(profile.selectedModel, field(R.string.ai_models_hint).text.toString())
                dialogSave().performClick()
            }
            await { graph.aiConfigurationSnapshot() != null }
            assertFalse(checkNotNull(graph.aiConfigurationSnapshot()).enabled)
            assertFalse(checkNotNull(graph.aiConfigurationSnapshot()).networkAllowed)
            assertEquals(profile.apiKey, graph.aiConfiguration.read().activeKey())
        } finally {
            release.countDown()
            activity?.let { onMain { it.finish() }; await { it.isDestroyed } }
            saveConfiguration(original)
        }
    }

    @Test fun providerDraftIsClearedOnAppSwitchWithoutSaving() = withSettings { screen ->
        val original = graph.aiConfiguration.read()
        val endpoint = "https://provider.example/unsaved"
        val model = "public-draft-model"
        val key = "public-draft-key"
        val drafts = onMain { listOf(field(R.string.ai_endpoint_hint), field(R.string.ai_models_hint), field(R.string.ai_key_hint)) }
        onMain {
            field(R.string.ai_endpoint_hint).setText(endpoint)
            field(R.string.ai_models_hint).setText(model)
            field(R.string.ai_key_hint).setText(key)
            screen.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        await { ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(screen) == Stage.STOPPED }
        onMain { assertTrue(drafts.all { it.text.isNullOrEmpty() }) }
        assertEquals(original, graph.aiConfiguration.read())
        instrumentation.targetContext.startActivity(Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        await { ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(screen) == Stage.RESUMED }
        onMain { assertNull(fieldOrNull(R.string.ai_endpoint_hint)) }
        openSettings(screen)
        onMain {
            assertTrue(field(R.string.ai_endpoint_hint).text.isNullOrEmpty())
            assertTrue(field(R.string.ai_models_hint).text.isNullOrEmpty())
            assertTrue(field(R.string.ai_key_hint).text.isNullOrEmpty())
        }
        assertEquals(original, graph.aiConfiguration.read())
    }

    @Test fun cancellingProviderDraftClearsFieldsAndDoesNotPersistIt() = withSettings { screen ->
        val original = graph.aiConfiguration.read()
        val drafts = fillDraft()
        onMain { windows().filterIsInstance<TextView>().single {
            it.isShown && it.id == android.R.id.button2
        }.performClick() }
        await { drafts.all { it.text.isNullOrEmpty() } }
        assertEquals(original, graph.aiConfiguration.read())
        openSettings(screen)
        onMain {
            assertTrue(field(R.string.ai_endpoint_hint).text.isNullOrEmpty())
            assertTrue(field(R.string.ai_models_hint).text.isNullOrEmpty())
            assertTrue(field(R.string.ai_key_hint).text.isNullOrEmpty())
        }
    }

    @Test fun destroyingProviderPageClearsDraftAndPreservesWindowProtection() = withSettings { screen ->
        val drafts = fillDraft()
        onMain {
            for (field in drafts) {
                assertFalse(field.isSaveEnabled)
                val params = field.rootView.layoutParams as WindowManager.LayoutParams
                assertTrue(params.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            screen.finish()
        }
        await { screen.isDestroyed && drafts.all { it.text.isNullOrEmpty() } }
    }

    private fun fillDraft(): List<EditText> = onMain {
        listOf(field(R.string.ai_endpoint_hint), field(R.string.ai_models_hint), field(R.string.ai_key_hint))
            .onEach { it.setText("public-unsaved-fixture") }
    }

    private fun conversationSwitch() = windows().filterIsInstance<MaterialSwitch>().single {
        it.isShown && it.text == it.context.getString(R.string.ai_save_conversations)
    }

    private fun withSettings(test: (MainActivity) -> Unit) {
        val original = graph.aiConfiguration.read()
        saveConfiguration(AiConfiguration())
        var activity: MainActivity? = null
        try {
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            openSettings(activity)
            test(activity)
        } finally {
            activity?.let { screen ->
                onMain { screen.finish() }
                await { screen.isDestroyed }
            }
            saveConfiguration(original)
        }
    }

    @Test fun rejectedEditorEndpointRetainsSavedFieldsAndDoesNotRevokeNetwork() {
        val original = graph.aiConfiguration.read()
        val profile = AiProviderProfile("fixture", "Fixture", "https://provider.example/fixture",
            "public-fixture-key", listOf("fixture-model"), "fixture-model")
        val fixture = AiConfiguration(enabled = true, networkAllowed = true, providers = listOf(profile), selectedProviderId = profile.id)
        saveConfiguration(fixture)
        var activity: MainActivity? = null
        try {
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val screen = activity
            openSettings(screen)
            onMain {
                field(R.string.ai_endpoint_hint).setText("http://invalid.example/fixture")
                dialogSave().performClick()
            }
            await { fieldOrNull(R.string.ai_endpoint_hint)?.let { input ->
                generateSequence(input.parent) { it.parent }
                    .filterIsInstance<com.google.android.material.textfield.TextInputLayout>().firstOrNull()?.error
            } != null }
            assertEquals(fixture.withoutCredentials(), graph.aiConfigurationSnapshot())
            onMain {
                field(R.string.ai_endpoint_hint).setText(profile.endpoint)
                assertEquals(profile.selectedModel, field(R.string.ai_models_hint).text.toString())
                dialogSave().performClick()
            }
            await { graph.aiConfigurationSnapshot() != null && fieldOrNull(R.string.ai_endpoint_hint) == null }
            val saved = checkNotNull(graph.aiConfigurationSnapshot())
            assertTrue(saved.enabled)
            assertTrue(saved.networkAllowed)
            assertEquals(profile.endpoint, saved.activeEndpoint())
            assertEquals(profile.selectedModel, saved.activeModel())
            assertTrue(saved.activeKey().isEmpty())
            assertTrue(saved.hasActiveKey())
            assertEquals(profile.apiKey, graph.aiConfiguration.read().activeKey())
        } finally {
            activity?.let { onMain { it.finish() } }
            saveConfiguration(original)
        }
    }

    @Test fun disablingAiAlsoDisablesNetworkAndPersistsBothSwitches() {
        val original = graph.aiConfiguration.read()
        val profile = AiProviderProfile("fixture", "Fixture", "https://provider.example/fixture",
            "public-fixture-key", listOf("fixture-model"), "fixture-model")
        saveConfiguration(AiConfiguration(enabled = true, networkAllowed = true,
            providers = listOf(profile), selectedProviderId = profile.id))
        var activity: MainActivity? = null
        try {
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            openSettings(activity)
            onMain {
                val switches = foreground().filterIsInstance<MaterialSwitch>().filter { it.isShown }
                val aiEnabled = switches.single { it.text == activity.getString(R.string.ai_enabled) }
                val aiNetwork = switches.single { it.text == activity.getString(R.string.ai_network) }
                assertTrue(aiEnabled.isChecked)
                assertTrue(aiNetwork.isChecked)
                aiEnabled.performClick()
                assertFalse(aiEnabled.isEnabled)
                assertFalse(aiNetwork.isEnabled)
            }
            // The repository publishes its snapshot before the main-thread save callback unfreezes the form.
            await {
                graph.aiConfigurationSnapshot()?.let { !it.enabled && !it.networkAllowed } == true &&
                    foreground().filterIsInstance<MaterialSwitch>().any {
                        it.isShown && it.text == activity.getString(R.string.ai_enabled) && it.isEnabled
                    }
            }
            onMain {
                val switches = foreground().filterIsInstance<MaterialSwitch>().filter { it.isShown }
                val enabled = switches.single { it.text == activity.getString(R.string.ai_enabled) }
                val network = switches.single { it.text == activity.getString(R.string.ai_network) }
                assertFalse("AI toggle state: enabled=${enabled.isChecked}, network=${network.isChecked}, " +
                    "controlsEnabled=${enabled.isEnabled}, activityWindow=${foreground().contains(activity.window.decorView)}",
                    enabled.isChecked)
                assertFalse(network.isChecked)
                assertFalse(network.isEnabled)
            }
        } finally {
            activity?.let { onMain { it.finish() } }
            saveConfiguration(original)
        }
    }

    private fun saveConfiguration(value: AiConfiguration) {
        val done = CountDownLatch(1)
        var success = false
        onMain { graph.updateAiConfiguration(value) { success = it; done.countDown() } }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertTrue(success)
    }

    private fun openSettings(activity: MainActivity) = await {
        views(activity.window.decorView).filterIsInstance<dev.zeroinput.ime.settings.SettingsScreenView>().single().let {
            if (it.category != dev.zeroinput.ime.settings.SettingsCategory.AI) {
                it.navigateTo(dev.zeroinput.ime.settings.SettingsCategory.AI)
            }
        }
        if (fieldOrNull(R.string.ai_endpoint_hint) == null) {
            val visible = WindowInspector.getGlobalWindowViews().lastOrNull()?.let(::views).orEmpty()
                .filterIsInstance<TextView>().filter { it.isShown }
            val edit = visible.firstOrNull { it.text.toString() == activity.getString(R.string.ai_edit_provider) }
            val add = visible.firstOrNull { it.id == android.R.id.button1 && it.text.toString() == activity.getString(R.string.ai_add_provider) }
            when {
                edit != null -> clickItem(edit)
                add != null -> {
                    val entry = visible.firstOrNull { it.text.toString().contains(" · ") }
                    if (entry != null) clickItem(entry) else add.performClick()
                }
                else -> views(activity.window.decorView).filterIsInstance<TextView>().single {
                    it.text.toString() == activity.getString(R.string.ai_settings)
                }.performClick()
            }
        }
        fieldOrNull(R.string.ai_provider_name)?.let { if (it.text.isNullOrBlank()) it.setText("Fixture") }
        fieldOrNull(R.string.ai_endpoint_hint) != null
    }

    private fun field(id: Int) = checkNotNull(fieldOrNull(id))
    private fun clickItem(view: View) {
        val parent = view.parent as? AdapterView<*>
        if (parent == null) view.performClick()
        else {
            val position = parent.getPositionForView(view)
            parent.performItemClick(view, position, parent.getItemIdAtPosition(position))
        }
    }
    private fun fieldOrNull(id: Int) = windows().filterIsInstance<EditText>().firstOrNull {
        it.isShown && it.hint?.toString() == it.context.getString(id)
    }
    private fun dialogSave() = windows().filterIsInstance<TextView>().single {
        it.isShown && it.id == android.R.id.button1
    }
    private fun windows() = WindowInspector.getGlobalWindowViews().flatMap(::views)
    private fun foreground() = WindowInspector.getGlobalWindowViews().lastOrNull()?.let(::views).orEmpty()
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        fail("AI settings fixture did not reach the expected state")
    }
    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }
}
