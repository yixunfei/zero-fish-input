package dev.zeroinput.ime.localmodel

import android.content.Intent
import android.icu.text.CompactDecimalFormat
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.progressindicator.LinearProgressIndicator
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.download.GitHubRoute
import dev.zeroinput.ime.download.GitHubRoutePicker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.security.MessageDigest
import java.text.NumberFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class LocalModelDownloadPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val models = (context.applicationContext as ZeroInputApplication).graph.localModels

    private fun page(voice: Boolean): ActivityScenario<LocalModelSettingsActivity> {
        val intent = if (voice) LocalModelSettingsActivity.voiceInput(context)
            else Intent(context, LocalModelSettingsActivity::class.java)
        return ActivityScenario.launch(intent)
    }

    @Test fun reviewedSpeechTokenTableIsReachableOverDeviceHttps() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicSpeechSourceProbe") == "true")
        verifySpeechTokens(GitHubRoute.DIRECT)
    }

    @Test fun reviewedSpeechTokenTableCanBeVerifiedThroughSelectedRelay() {
        val relay = InstrumentationRegistry.getArguments().getString("publicSpeechRelayProbe")
        assumeTrue(relay != null)
        verifySpeechTokens(GitHubRoute.entries.single { it.relay == relay })
    }

    private fun verifySpeechTokens(route: GitHubRoute) {
        val entry = LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }
        val source = checkNotNull(entry.source)
        val file = entry.release.files.single { it.name == "tokens.txt" }
        val transfer = LocalModelTransfer()
        val data = LocalModelDownloadTransport().open(source, file, transfer, route = route).use { it.readBytes() }
        assertTrue(data.size.toLong() == file.bytes)
        assertTrue(MessageDigest.getInstance("SHA-256").digest(data).modelHex() == file.sha256)
    }

    @Test fun reviewedSingleFileTextModelsHaveVerifiablePrefixesOverDeviceHttps() {
        val id = InstrumentationRegistry.getArguments().getString("publicSingleTextProbe")
        assumeTrue(id != null)
        val hash = when (id) {
            "qwen3-0-6b" -> "e7024e3925bc859009fa3ee6804c0c93704176f8953f913ee8ba81617be94a1f"
            "qwen3-1-7b" -> "50d6d84cf6da3c5e1fd6de9912743d4858c9ed339d02f51c1ad2931094b076cf"
            else -> error("Select a reviewed single-file text model")
        }
        verifyPrefixes(checkNotNull(id), listOf(hash))
    }

    @Test fun reviewedProjectShardsHaveVerifiablePrefixesOverDeviceHttps() {
        val id = InstrumentationRegistry.getArguments().getString("publicProjectShardProbe")
        assumeTrue(id != null)
        val hashes = when (id) {
            "phi-4-mini-instruct" -> listOf(
                "6306bb92dd92c6db6c65b6dae0093ed5d861a3ad7e9233e14ce025076f64733b",
                "b0796a14bc99f4a71b6847d3b6bbd910b7dc3fc71bd32a104863fec1f7c8a832",
            )
            "qwen3-4b" -> listOf(
                "6e4957babf2c311d27fc11f57a39206259828121dcc048bb35f6a0b715601fed",
                "ae5ac480bc4e14b3a8fea0429847614267277d4f0bf2f125580346ab1f672c29",
            )
            else -> error("Select a reviewed project release")
        }
        verifyPrefixes(checkNotNull(id), hashes)
    }

    private fun verifyPrefixes(id: String, hashes: List<String>) {
        val entry = LocalModelCatalog.entries.single { it.release.id == id }
        val source = checkNotNull(entry.source)
        check(entry.openForDownloads && entry.chat != null)
        val files = entry.release.files
        check(files.size == hashes.size)
        val transport = LocalModelDownloadTransport()
        for ((file, expected) in files.zip(hashes)) {
            val sample = ByteArray(64 * 1024)
            DataInputStream(transport.open(source, file, LocalModelTransfer())).use { it.readFully(sample) }
            assertTrue(MessageDigest.getInstance("SHA-256").digest(sample).modelHex() == expected)
        }
    }

    @Test fun verifiedSpeechDownloadOffersOneExplicitSwitchAndRejectsStaleButtons() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicZipformerProbe") == "true")
        val settings = (context.applicationContext as ZeroInputApplication).graph.settings
        val entry = checkNotNull(LocalModelCatalog.speechModel(NcnnModels.ZH))
        val release = entry.release
        val previous = settings.dictationModelId
        val enabled = settings.localDictationEnabled
        check(models.store.status(release.id) == LocalModelStore.Status(null, false))
        val fixtures = context.noBackupFilesDir.resolve("local-model-cpu-probe/zh")
        fun button(label: Int) = views().filterIsInstance<Button>().singleOrNull { it.text == context.getString(label) }
        try {
            settings.dictationModelId = LocalModelCatalog.DICTATION_ID
            settings.localDictationEnabled = false
            page(true).use { scenario ->
                val retry = java.util.concurrent.atomic.AtomicReference<LocalModelStore.Retry>()
                scenario.onActivity { retry.set(it.downloadRow(release)) }
                models.store.install(release, { fixtures.resolve(it.name).inputStream() }, {}, { false }, {})
                models.refresh()
                await(10_000) { models.isInstalled(release.id) }
                scenario.onActivity { activity ->
                    assertTrue(button(R.string.voice_use_now) == null)
                    activity.finishDownload(retry.get(), LocalModels.InstallResult.VERIFICATION_FAILED)
                    assertTrue(button(R.string.voice_use_now) == null)
                    activity.finishDownload(activity.downloadRow(release), LocalModels.InstallResult.INSTALLED)
                    assertTrue(settings.dictationModelId == LocalModelCatalog.DICTATION_ID)
                    assertFalse(settings.localDictationEnabled)
                }
                press { it.text == context.getString(R.string.voice_not_now) }
                instrumentation.waitForIdleSync()
                val current = java.util.concurrent.atomic.AtomicReference<LocalModelStore.Retry>()
                scenario.onActivity { activity ->
                    assertTrue(settings.dictationModelId == LocalModelCatalog.DICTATION_ID)
                    assertFalse(settings.localDictationEnabled)
                    current.set(activity.downloadRow(release))
                    activity.finishDownload(current.get(), LocalModels.InstallResult.INSTALLED)
                }
                await(5_000) { onMain { button(R.string.voice_use_now) != null } }
                scenario.onActivity { activity ->
                    val use = checkNotNull(button(R.string.voice_use_now))
                    assertTrue(use.filterTouchesWhenObscured)
                    use.performClick()
                    assertTrue(settings.dictationModelId == release.id && settings.localDictationEnabled)
                    activity.finishDownload(current.get(), LocalModels.InstallResult.INSTALLED)
                }
                instrumentation.waitForIdleSync()
                val stale = java.util.concurrent.atomic.AtomicReference<Button>()
                scenario.onActivity { activity ->
                    assertTrue(button(R.string.voice_use_now) == null)
                    assertTrue(views().filterIsInstance<RadioButton>().single { it.text.startsWith(entry.name) }.isChecked)
                    assertTrue(views().filterIsInstance<android.widget.CompoundButton>().single {
                        it.text == context.getString(R.string.local_model_enable_dictation)
                    }.isChecked)
                    settings.dictationModelId = SpeechModels.ONNX
                    activity.finishDownload(activity.downloadRow(release), LocalModels.InstallResult.INSTALLED)
                }
                await(5_000) { onMain { button(R.string.voice_use_now) != null } }
                scenario.onActivity { stale.set(checkNotNull(button(R.string.voice_use_now))) }
                scenario.recreate()
                scenario.onActivity {
                    stale.get().performClick()
                    assertTrue(settings.dictationModelId == SpeechModels.ONNX)
                    assertTrue(button(R.string.voice_use_now) == null)
                }
            }
        } finally {
            settings.dictationModelId = previous
            settings.localDictationEnabled = enabled
            models.store.remove(release.id)
            models.refresh()
        }
    }

    @Test fun speechSelectionSurvivesRecreationAndRemovalNeverSwitchesToAnotherModel() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicZipformerProbe") == "true")
        val settings = (context.applicationContext as ZeroInputApplication).graph.settings
        val previous = settings.dictationModelId
        val enabled = settings.localDictationEnabled
        val ids = listOf(NcnnModels.ZH, NcnnModels.BILINGUAL)
        check(ids.all { models.store.status(it) == LocalModelStore.Status(null, false) })
        val installed = mutableListOf<String>()
        fun choice(id: String) = views().filterIsInstance<android.widget.RadioButton>().singleOrNull {
            val name = checkNotNull(LocalModelCatalog.speechModel(id)).name
            it.text.startsWith(name)
        }
        try {
            for (id in ids) {
                val release = checkNotNull(LocalModelCatalog.speechModel(id)).release
                val folder = if (id == NcnnModels.ZH) "zh" else "zh-en"
                val fixtures = context.noBackupFilesDir.resolve("local-model-cpu-probe/$folder")
                models.store.install(release, { fixtures.resolve(it.name).inputStream() }, {}, { false }, {})
                installed += id
            }
            page(true).use { scenario ->
                await(10_000) { onMain { ids.all { choice(it)?.isEnabled == true } } }
                for (id in ids) {
                    assertTrue(onMain { checkNotNull(choice(id)).performClick() })
                    assertTrue(settings.dictationModelId == id)
                    scenario.recreate()
                    await(10_000) { onMain { choice(id)?.isChecked == true } }
                }
                val done = CountDownLatch(1)
                models.remove(NcnnModels.BILINGUAL) { if (it) done.countDown() }
                assertTrue(done.await(10, TimeUnit.SECONDS))
                await(10_000) { onMain {
                    choice(NcnnModels.BILINGUAL) == null && choice(NcnnModels.ZH)?.isChecked == false
                } }
                assertFalse(models.isInstalled(settings.dictationModelId))
                assertTrue(settings.localDictationEnabled == enabled)
            }
        } finally {
            settings.dictationModelId = previous
            installed.forEach { models.store.remove(it) }
            models.refresh()
        }
    }

    @Test fun extraSpeechChoicesSurviveRecreationAndOnlyRemoveTheirOwnInstallation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicExtraChoices") == "true")
        val settings = (context.applicationContext as ZeroInputApplication).graph.settings
        val previous = settings.dictationModelId
        val enabled = settings.localDictationEnabled
        val ids = buildList {
            add(LocalModelCatalog.DICTATION_ID)
            add(SpeechModels.TINY)
            if (dev.zeroinput.ime.BuildConfig.VERIFY_VOX) add(SpeechModels.VOX)
        }
        check(ids.all { models.store.status(it) == LocalModelStore.Status(null, false) })
        val installed = mutableListOf<String>()
        fun choice(id: String) = views().filterIsInstance<RadioButton>().singleOrNull {
            val name = when (id) {
                SpeechModels.ONNX -> context.getString(R.string.voice_sherpa_onnx)
                LocalModelCatalog.DICTATION_ID -> context.getString(R.string.voice_original_onnx)
                else -> checkNotNull(LocalModelCatalog.speechModel(id)).name
            }
            it.text.startsWith(name)
        }
        try {
            val root = context.noBackupFilesDir.resolve("local-model-cpu-probe")
            for (id in ids) {
                val release = checkNotNull(LocalModelCatalog.speechModel(id)).release
                val fixtures = if (id == LocalModelCatalog.DICTATION_ID) root else root.resolve(id)
                models.store.install(release, { fixtures.resolve(it.name).inputStream() }, {}, { false }, {})
                installed += id
            }
            page(true).use { scenario ->
                for (id in ids + SpeechModels.ONNX) {
                    await(10_000) { onMain { choice(id)?.isEnabled == true } }
                    assertTrue(onMain { checkNotNull(choice(id)).performClick() })
                    assertTrue(settings.dictationModelId == id)
                    scenario.recreate()
                    await(10_000) { onMain { choice(id)?.isChecked == true } }
                    if (id == LocalModelCatalog.DICTATION_ID) continue
                    val entry = checkNotNull(LocalModelCatalog.speechModel(id))
                    press { it.contentDescription == context.getString(R.string.local_model_remove_named, entry.name) }
                    if (id == SpeechModels.ONNX) {
                        assertTrue(onMain { views().filterIsInstance<TextView>().any {
                            it.text == context.getString(R.string.voice_remove_shared)
                        } })
                    }
                    press { it.text == context.getString(R.string.local_model_remove) && it.contentDescription == null }
                    await(20_000) { onMain { choice(id) == null } && models.store.installed(entry.release.id) == null }
                    assertTrue(settings.dictationModelId == id)
                    assertTrue(onMain { (choice(LocalModelCatalog.DICTATION_ID) == null) == (id == SpeechModels.ONNX) })
                }
                assertTrue(settings.localDictationEnabled == enabled)
            }
        } finally {
            settings.dictationModelId = previous
            installed.forEach { models.store.remove(it) }
            models.refresh()
        }
    }

    @Test fun modelSummariesSeparateDownloadSizeFromRecommendedDeviceRam() {
        val sizes = listOf("239.5 MB", "396.7 MB", "1.11 GB", "2.49 GB", "2.50 GB", "25.0 MB", "53.0 MB", "39.2 MB", "26.0 MB")
        for (locale in listOf(java.util.Locale.SIMPLIFIED_CHINESE, java.util.Locale.US)) {
            val config = android.content.res.Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localized = context.createConfigurationContext(config)
            LocalModelCatalog.entries.forEachIndexed { index, entry ->
                val lines = localized.modelListSummary(entry).lines()
                assertTrue(sizes[index] in lines.first())
                val ram = entry.recommendedRamGb
                if (ram == null) assertTrue(lines.size == 1)
                else assertTrue(lines.size == 2 && lines.last() == if (locale.language == "zh")
                    "建议手机运行内存至少 $ram GB" else "$ram GB RAM or more recommended")
            }
        }
    }

    @Test fun offlineCatalogExposesPinnedDetailsInDownloadOrder() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalCatalogProbe") == "true")
        val entries = LocalModelCatalog.entries.sortedBy { it.release.downloadBytes }
        val expectedSizes = listOf(24_958_874L, 39_185_302L, 53_023_752L, 239_549_735L, 396_705_472L,
            1_107_409_472L, 2_491_874_464L, 2_497_280_448L)
        val local = if (dev.zeroinput.ime.BuildConfig.VERIFY_VOX) listOf(26_004_433L) else emptyList()
        assertTrue(entries.map { it.release.downloadBytes } == (expectedSizes + local).sorted())
        for (voice in listOf(true, false)) {
            val visible = if (voice) LocalModelCatalog.speech else entries.filter { it.chat != null }
            verifyPage(voice, visible)
        }
        assertTrue(entries.none { models.isInstalled(it.release.id) })
        assertTrue(models.worker.activeModelId() == null)
    }

    private fun verifyPage(voice: Boolean, entries: List<LocalModelEntry>) {
        page(voice).use {
            val buttons = entries.map { context.getString(R.string.local_model_view_details_named, it.name) }
            val acceptLabel = context.getString(R.string.local_model_accept_download)
            await(10_000) { onMain {
                views().filterIsInstance<Button>().map { it.contentDescription }.filter { it in buttons }.toList() == buttons
            } }
            onMain {
                val expected = if (voice) R.string.local_model_enable_dictation else R.string.local_model_enable_ai
                val hidden = if (voice) R.string.local_model_enable_ai else R.string.local_model_enable_dictation
                val labels = views().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                assertTrue(context.getString(expected) in labels && context.getString(hidden) !in labels)
                assertTrue(LocalModelCatalog.entries.filter { it !in entries }.none { it.name in labels })
                true
            }
            for ((entry, button) in entries.zip(buttons)) {
                assertTrue(onMain { views().filterIsInstance<TextView>().any { it.text == context.modelListSummary(entry) } })
                press { it.contentDescription == button }
                await(10_000) { onMain {
                    val message = views().filterIsInstance<TextView>().firstOrNull { it.id == android.R.id.message }
                        ?: return@onMain false
                    verifyCatalogMessage(entry, message)
                    assertFalse(views().filterIsInstance<Button>().any { it.text == acceptLabel })
                    true
                } }
                press { it.text == context.getString(R.string.local_model_details_close) }
                val download = context.getString(R.string.local_model_download_named, entry.name)
                if (entry.release.id == SpeechModels.VOX) {
                    assertTrue(onMain { views().filterIsInstance<Button>().none { it.contentDescription == download } })
                    continue
                }
                press { it.contentDescription == download }
                if (entry.release.id == SpeechModels.TINY) {
                    checkDirectOnly()
                } else {
                    checkFreshChoice()
                    for (relay in GitHubRoute.entries.filter { it.relay != null }) {
                        chooseRoute(relay)
                        chooseRoute(GitHubRoute.DIRECT)
                    }
                    chooseRoute(GitHubRoute.entries.first { it.relay != null })
                }
                await(10_000) { onMain {
                    val message = views().filterIsInstance<TextView>().firstOrNull { it.id == android.R.id.message }
                        ?: return@onMain false
                    message.text.contains(context.purpose(entry)) && hasExpectedAdvice(entry, message.text) &&
                        message.text.contains(checkNotNull(entry.source).license.displayName) &&
                        views().filterIsInstance<Button>().any { it.text == acceptLabel }
                } }
                press { it.text == context.getString(R.string.cancel) }
            }
        }
    }

    private fun hasExpectedAdvice(entry: LocalModelEntry, text: CharSequence) =
        LocalModelCatalog.entries.mapNotNull { it.recommendedRamGb }.distinct().all { ram ->
            (context.getString(R.string.local_model_recommended_ram, ram) in text) == (entry.recommendedRamGb == ram)
        }

    private fun verifyCatalogMessage(entry: LocalModelEntry, message: TextView) {
        val release = entry.release
        val locale = message.resources.configuration.locales[0]
        val sizes = NumberFormat.getIntegerInstance(locale)
        val parameters = CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.SHORT)
            .apply { maximumFractionDigits = 2 }
        val text = message.text.toString()
        assertTrue(hasExpectedAdvice(entry, text))
        entry.parameterCount?.let { assertTrue(parameters.format(it) in text) }
        assertTrue(sizes.format(release.downloadBytes) in text && sizes.format(release.installedBytes) in text)
        if (release.id == SpeechModels.VOX) {
            assertTrue(entry.source == null && !entry.openForDownloads)
        } else {
            val source = checkNotNull(entry.source)
            assertTrue(source.repository in text && source.revision in text && source.license.displayName in text)
            entry.upstreamWeights.let { weights ->
                assertTrue(message.context.getString(R.string.local_model_catalog_upstream_weights, weights.repository,
                    weights.revision) in text)
            }
        }
        assertTrue(entry.modelCard in text && release.fingerprint in text)
        val (format, languages) = when (entry.release.id) {
            SpeechModels.TINY -> R.string.voice_tiny_format to R.string.local_model_languages_zh
            SpeechModels.VOX -> R.string.voice_vox_format to R.string.local_model_languages_zh
            NcnnModels.ZH -> R.string.local_model_format_ncnn to R.string.local_model_languages_zh
            NcnnModels.BILINGUAL -> R.string.local_model_format_ncnn to R.string.local_model_languages_bilingual
            LocalModelCatalog.DICTATION_ID -> R.string.local_model_format_onnx to R.string.local_model_languages_speech
            else -> R.string.local_model_format_gguf to R.string.local_model_languages_text
        }
        assertTrue(text.contains(message.context.getString(format)))
        assertTrue(text.contains(message.context.getString(languages)))
        assertTrue((message.context.getString(R.string.local_model_stego_unavailable) in text) == (entry.chat != null))
        var nextFile = 0
        for (file in release.files) {
            val name = text.indexOf(file.name, nextFile)
            val hash = text.indexOf(file.sha256, maxOf(nextFile, name))
            assertTrue(name >= nextFile && hash > name)
            assertTrue(sizes.format(file.bytes) in text.substring(name, hash))
            nextFile = hash + file.sha256.length
        }
    }

    @Test fun offlineDownloadShowsNetworkFailureAndLeavesAConfirmedRetryAvailable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicSpeechOfflineProbe") == "true")
        val connectivity = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("dumpsys connectivity"),
        ).bufferedReader().use { it.readText() }
        check("Active default network: none" in connectivity) { "Test requires an offline emulator" }
        val entries = LocalModelCatalog.entries.filterNot { it.release.id == SpeechModels.VOX }
        assertTrue(entries.all { it.openForDownloads })
        entries.forEach(::verifyOfflineRetry)
    }

    private fun verifyOfflineRetry(entry: LocalModelEntry) {
        check(models.store.installed(entry.release.id) == null) { "Use a clean emulator without this model" }
        page(entry.chat == null).use { scenario ->
            // Between activities the test context can temporarily use the system language.
            val networkFailure = context.getString(R.string.local_model_source_unavailable)
            press { it.contentDescription == context.getString(R.string.local_model_download_named, entry.name) }
            val directOnly = entry.release.id == SpeechModels.TINY
            confirmScreenChoice(scenario, keepAwake = entry.chat != null, directOnly = directOnly)
            await(25_000) { onMain { views().filterIsInstance<TextView>().any { it.text == networkFailure } } }
            assertScreenChoice(scenario, false)
            assertFalse(models.isInstalled(entry.release.id))
            assertTrue(models.store.installed(entry.release.id) == null)
            press { it.contentDescription == context.getString(R.string.local_model_download_named, entry.name) }
            if (directOnly) checkDirectOnly() else checkFreshChoice()
            await(10_000) { onMain { views().filterIsInstance<Button>().any {
                it.isEnabled && it.text == context.getString(R.string.local_model_accept_download)
            } } }
            assertFalse(models.isInstalled(entry.release.id))
        }
    }

    private fun assertScreenChoice(scenario: ActivityScenario<LocalModelSettingsActivity>, expected: Boolean) {
        scenario.onActivity { assertTrue((it.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0) == expected) }
    }

    private fun chooseRoute(route: GitHubRoute) {
        assertTrue(onMain {
            val picker = views().filterIsInstance<GitHubRoutePicker>().single()
            val buttons = walk(picker).filterIsInstance<RadioButton>().toList()
            val label = route.relay?.let { context.getString(R.string.github_route_relay, it) }
                ?: context.getString(R.string.github_route_direct)
            val option = buttons.single { it.text == label }
            option.requestRectangleOnScreen(android.graphics.Rect(0, 0, option.width, option.height), true)
            assertTrue(option.isEnabled && option.isClickable && option.getGlobalVisibleRect(android.graphics.Rect()))
            // CompoundButton toggles before reporting whether a separate click listener handled it.
            option.performClick()
            assertTrue(picker.route == route && buttons.single { it.isChecked } === option)
            val disclosed = walk(picker).filterIsInstance<TextView>().any {
                it.text == context.getString(R.string.github_route_notice)
            }
            disclosed == (route.relay != null)
        })
    }

    private fun checkDirectOnly() {
        await(10_000) { onMain {
            val text = views().filterIsInstance<TextView>().singleOrNull { it.id == android.R.id.message }
                ?: return@onMain false
            if ("raw.githubusercontent.com/dkaraush/tinyasr" !in text.text) return@onMain false
            assertFalse(views().any { it is GitHubRoutePicker })
            assertFalse(views().filterIsInstance<TextView>().any { it.text == context.getString(R.string.github_route_notice) })
            true
        } }
    }

    private fun checkFreshChoice() {
        await(10_000) { onMain {
            val picker = views().filterIsInstance<GitHubRoutePicker>().singleOrNull() ?: return@onMain false
            val title = walk(picker).filterIsInstance<TextView>().single { it.text == context.getString(R.string.github_route_title) }
            val buttons = walk(picker).filterIsInstance<RadioButton>().toList()
            if (!title.getGlobalVisibleRect(android.graphics.Rect()) || buttons.any { it.height == 0 }) return@onMain false
            assertTrue(buttons.size == GitHubRoute.entries.size && picker.route == GitHubRoute.DIRECT)
            assertTrue(buttons.single { it.isChecked }.text == context.getString(R.string.github_route_direct))
            assertTrue(buttons.all { it.height >= 48 * context.resources.displayMetrics.density && it.filterTouchesWhenObscured })
            assertFalse(walk(picker).filterIsInstance<TextView>().any { it.text == context.getString(R.string.github_route_notice) })
            true
        } }
        // Short landscape screens scroll. Every control and the license must be reachable.
        await(10_000) { onMain {
            val box = views().filterIsInstance<CheckBox>().singleOrNull {
                it.text == context.getString(R.string.local_model_keep_awake)
            } ?: return@onMain false
            val terms = views().filterIsInstance<TextView>().firstOrNull { it.id == android.R.id.message }
            val start = terms ?: return@onMain false
            val area = android.graphics.Rect(0, 0, start.width, 1)
            start.requestRectangleOnScreen(area, true)
            !box.isChecked && box.isEnabled && box.getGlobalVisibleRect(android.graphics.Rect()) &&
                start.getGlobalVisibleRect(android.graphics.Rect())
        } }
    }

    private fun confirmScreenChoice(scenario: ActivityScenario<LocalModelSettingsActivity>, keepAwake: Boolean,
        accept: Int = R.string.local_model_accept_download, directOnly: Boolean = false) {
        if (directOnly) checkDirectOnly() else checkFreshChoice()
        if (keepAwake) assertTrue(onMain {
            val option = views().filterIsInstance<CheckBox>().single { it.text == context.getString(R.string.local_model_keep_awake) }
            option.performClick()
            option.isChecked
        })
        assertScreenChoice(scenario, false)
        // AlertDialog posts its positive action. Queue the observation before the worker can post failure.
        val confirmed = java.util.concurrent.CompletableFuture<Boolean>()
        scenario.onActivity { activity ->
            val button = views().filterIsInstance<Button>().single { it.text == context.getString(accept) }
            assertTrue(button.isEnabled && button.performClick())
            activity.window.decorView.post {
                confirmed.complete(activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0)
            }
        }
        assertTrue(confirmed.get(5, java.util.concurrent.TimeUnit.SECONDS) == keepAwake)
    }

    @Test fun progressUsesCumulativeBytesAcrossFilesAndDoesNotClaimEarlyInstallation() {
        for (locale in listOf(java.util.Locale.SIMPLIFIED_CHINESE, java.util.Locale.US)) {
            val config = android.content.res.Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localized = context.createConfigurationContext(config)
            fun label(release: LocalModelRelease, bytes: Long) = localized.downloadProgressLabel(release, bytes)
            val single = LocalModelCatalog.entries.single { it.release.id == "qwen3-1-7b" }.release
            val split = LocalModelCatalog.entries.single { it.release.id == "qwen3-4b" }.release
            val chinese = locale.language == "zh"
            assertTrue(label(single, 0) == localized.getString(R.string.local_model_connecting))
            assertTrue(label(single, 2_300_000L) == (if (chinese) "下载中 · 0%\n2.3 / 1107.4 MB"
                else "Downloading · 0%\n2.3 / 1107.4 MB"))
            val boundary = split.files.first().bytes
            assertTrue(label(split, boundary).startsWith(if (chinese) "文件 1/2" else "File 1/2"))
            assertTrue(label(split, boundary + 1).startsWith(if (chinese) "文件 2/2" else "File 2/2"))
            assertTrue(label(split, 2_200_000_000L).endsWith("88%\n2200.0 / 2497.3 MB"))
            assertTrue("99%" in label(split, split.downloadBytes - 1))
            assertTrue(label(split, split.downloadBytes) == localized.getString(R.string.local_model_verifying_download))
        }
    }

    @Test fun interruptedDownloadRequiresConfirmationAndCannotSurviveLeavingSettings() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicResumeUiProbe") == "true")
        val shell = instrumentation.uiAutomation
        fun read(command: String) = ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
        check(read("getprop ro.kernel.qemu").trim() == "1")
        check("Active default network: none" in read("dumpsys connectivity"))
        val entry = LocalModelCatalog.entries.single { it.release.id == "phi-4-mini-instruct" }
        val id = entry.release.id
        check(models.store.installed(id) == null)
        val modelDir = context.noBackupFilesDir.resolve("local-models/$id")
        fun staged() = modelDir.listFiles().orEmpty().any { it.name.startsWith("staging-") }
        fun visible(label: String) = onMain { views().any { it.isEnabled && it.contentDescription == label } }
        page(entry.chat == null).use { scenario ->
            val resume = context.getString(R.string.local_model_resume_named, entry.name)
            val discard = context.getString(R.string.local_model_discard_named, entry.name)
            val download = context.getString(R.string.local_model_download_named, entry.name)
            await(10_000) { visible(download) }
            repeat(3) { attempt ->
                lateinit var row: LocalModelStore.Retry
                scenario.onActivity { row = it.downloadRow(entry.release) }
                org.junit.Assert.assertThrows(ModelSourceTimeout::class.java) {
                    models.store.download(row, LocalModelTransfer(), { _, _ ->
                        object : java.io.ByteArrayInputStream(ByteArray(4096)) {
                            override fun read(bytes: ByteArray, start: Int, length: Int): Int {
                                if (available() == 0) throw ModelSourceTimeout()
                                return super.read(bytes, start, length)
                            }
                        }
                    }, {}, {})
                }
                press { it.text == context.getString(R.string.local_model_check) }
                // A previous live install may require hashing several gigabytes on this emulator.
                await(120_000) { visible(resume) && visible(discard) }
                assertTrue(staged() && row.bytes == 4096L && !models.isInstalled(id))
                press { it.contentDescription == resume }
                await(10_000) { onMain {
                    views().filterIsInstance<Button>().any { it.text == context.getString(R.string.local_model_accept_resume) } &&
                        views().filterIsInstance<TextView>().any { it.id == android.R.id.message && hasExpectedAdvice(entry, it.text) }
                } }
                assertTrue(staged() && row.bytes == 4096L)
                checkFreshChoice()
                if (attempt == 0) {
                    chooseRoute(GitHubRoute.entries.first { it.relay != null })
                    press { it.contentDescription == null && it.text == context.getString(R.string.local_model_discard) }
                    await(10_000) { visible(download) && !staged() }
                } else if (attempt == 1) {
                    press { it.text == context.getString(R.string.local_model_accept_resume) }
                    val unavailable = context.getString(R.string.local_model_source_unavailable)
                    await(25_000) { visible(resume) && onMain {
                        views().filterIsInstance<TextView>().any { it.text == unavailable }
                    } }
                    assertTrue(staged() && row.bytes == 4096L && !models.isInstalled(id))
                    scenario.recreate()
                    await(10_000) { visible(download) && !visible(resume) && !staged() }
                } else {
                    leaveDuringQueuedResume(scenario, row)
                    await(10_000) { visible(download) && !visible(resume) && !staged() }
                    press { it.contentDescription == download }
                    checkFreshChoice()
                }
                assertTrue(row.revoked && row.bytes == 0L && !models.isInstalled(id))
            }
        }
    }

    private fun leaveDuringQueuedResume(
        scenario: ActivityScenario<LocalModelSettingsActivity>,
        row: LocalModelStore.Retry,
    ) {
        // Hold the serial storage worker after verification so offline failure cannot race the lifecycle checks.
        val ready = CountDownLatch(1)
        val release = CountDownLatch(1)
        val gate = checkNotNull(models.verifyInstalled {
            ready.countDown()
            release.await(30, TimeUnit.SECONDS)
        })
        try {
            assertTrue(ready.await(120, TimeUnit.SECONDS))
            confirmScreenChoice(scenario, keepAwake = true, accept = R.string.local_model_accept_resume)
            scenario.moveToState(Lifecycle.State.STARTED)
            assertScreenChoice(scenario, false)
            assertTrue(!row.revoked && row.bytes == 4096L)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertScreenChoice(scenario, true)
            scenario.moveToState(Lifecycle.State.CREATED)
            assertTrue(row.revoked && row.bytes == 0L)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertScreenChoice(scenario, false)
        } finally {
            release.countDown()
            gate.close()
        }
    }

    /** On a disposable emulator, the host disconnects and reconnects at the two status events. */
    @Test fun confirmedResumeContinuesFromTheRetainedProgressAfterAnActualDisconnect() {
        val id = InstrumentationRegistry.getArguments().getString("publicModelInterruptionId")
        assumeTrue(id != null)
        val finishSplit = InstrumentationRegistry.getArguments().getString("publicFinishSplitDownload") == "true"
        val seed = InstrumentationRegistry.getArguments().getString("publicSplitPrefixReplay") == "true"
        check(!seed || finishSplit)
        fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText() }
        check(shell("getprop ro.kernel.qemu").trim() == "1")
        val entry = LocalModelCatalog.entries.single { it.release.id == id }
        check(entry.openForDownloads && models.store.installed(entry.release.id) == null)
        val firstFileBytes = if (finishSplit) {
            check(entry.chat != null && entry.release.files.size == 2)
            entry.release.files.first().bytes
        } else 0L
        val directory = context.noBackupFilesDir.resolve("local-models/${entry.release.id}")
        fun staged() = directory.listFiles().orEmpty().filter { it.name.startsWith("staging-") }
        fun bytes(directory: java.io.File) = directory.listFiles().orEmpty().sumOf { it.length() }
        fun signal(event: String, bytes: Long) = instrumentation.sendStatus(2, android.os.Bundle().apply {
            putString("model_network_event", event)
            putLong("model_progress_bytes", bytes)
        })
        val download = context.getString(R.string.local_model_download_named, entry.name)
        val resume = context.getString(R.string.local_model_resume_named, entry.name)
        fun visible(label: String) = onMain { views().any { it.isEnabled && it.contentDescription == label } }
        fun failure(): String? {
            var reason: String? = null
            instrumentation.runOnMainSync {
                if (views().any { it.isEnabled && (it.contentDescription == resume || it.contentDescription == download) }) {
                    reason = downloadFailure()
                }
            }
            return reason
        }
        page(entry.chat == null).use { scenario ->
            val before = if (seed) {
                val prefix = stageSplitPrefix(scenario, entry)
                signal("seeded", prefix)
                press { it.contentDescription == resume }
                confirmScreenChoice(scenario, keepAwake = true, accept = R.string.local_model_accept_resume)
                prefix
            } else {
                press { it.contentDescription == download }
                confirmScreenChoice(scenario, keepAwake = true)
                firstFileBytes
            }
            await(if (finishSplit) 46 * 60_000L else 120_000L) {
                failure()?.let { error("Download reported $it before interruption") }
                (staged().singleOrNull()?.let(::bytes) ?: 0L) >= before + 512 * 1024
            }
            val partial = staged().single()
            if (finishSplit) assertTrue(partial.resolve(entry.release.files.first().name).length() == firstFileBytes)
            signal("disconnect", bytes(partial))
            await(45_000) { "Active default network: none" in shell("dumpsys connectivity") }
            await(90_000) { visible(resume) }
            assertScreenChoice(scenario, false)
            val retained = bytes(partial)
            assertTrue(retained > before && retained < entry.release.downloadBytes)
            signal("reconnect", retained)
            await(45_000) { Regex("Active default network: [0-9]+").containsMatchIn(shell("dumpsys connectivity")) }
            press { it.contentDescription == resume }
            assertTrue(bytes(partial) == retained && !models.isInstalled(entry.release.id))
            confirmScreenChoice(scenario, keepAwake = true, accept = R.string.local_model_accept_resume)
            await(120_000) {
                failure()?.let { error("Resume reported $it. Retained ${bytes(partial)} of $retained bytes") }
                val current = bytes(partial)
                check(current >= retained) { "The resumed file lost its prefix" }
                current >= retained + 512 * 1024 && onMain { views().filterIsInstance<LinearProgressIndicator>().any {
                    it.progress >= (retained * 100 / entry.release.downloadBytes).toInt()
                } }
            }
            signal("continued", bytes(partial))
            assertScreenChoice(scenario, true)
            if (finishSplit) {
                await(46 * 60_000L) {
                    failure()?.let { error("Installation reported $it after resuming the second file") }
                    models.isInstalled(entry.release.id) && visible(context.getString(R.string.local_model_remove_named, entry.name))
                }
                assertTrue(staged().isEmpty())
                assertScreenChoice(scenario, false)
                verifyInstalledFiles(entry)
                signal("installed", entry.release.downloadBytes)
                if (InstrumentationRegistry.getArguments().getString("keepPublicModel") != "true") delete(entry)
                return@use
            }
            press { it.contentDescription == context.getString(R.string.local_model_cancel_named, entry.name) }
            await(20_000) { visible(download) && staged().isEmpty() }
            assertScreenChoice(scenario, false)
            assertFalse(models.isInstalled(entry.release.id))
        }
    }

    // Optional public fixture for weak links. Never count this as a complete online download.
    private fun stageSplitPrefix(scenario: ActivityScenario<LocalModelSettingsActivity>, entry: LocalModelEntry): Long {
        val release = entry.release
        val fixtures = context.noBackupFilesDir.resolve("local-model-cpu-probe")
        val cutoff = release.downloadBytes - 12L * 1024 * 1024
        lateinit var row: LocalModelStore.Retry
        scenario.onActivity { row = it.downloadRow(release) }
        org.junit.Assert.assertThrows(ModelSourceUnavailable::class.java) {
            models.store.download(row, LocalModelTransfer(), { file, offset ->
                check(offset == 0L)
                fixtures.resolve(file.name).inputStream()
            }, { error("Unfinished replay must not activate") }, { received ->
                if (received >= cutoff) throw ModelSourceUnavailable()
            })
        }
        check(row.bytes in cutoff until release.downloadBytes && !models.isInstalled(release.id))
        press { it.text == context.getString(R.string.local_model_check) }
        return row.bytes
    }

    /** Opt-in only. Every byte comes through the settings transport on an empty test emulator. */
    @Test fun installFromAnEmptyPageWithExplicitNetworkRetries() {
        val args = InstrumentationRegistry.getArguments()
        val id = args.getString("publicModelFromZeroId")
        assumeTrue(id != null)
        val emulator = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("getprop ro.kernel.qemu"),
        ).bufferedReader().use { it.readText().trim() }
        check(emulator == "1" && !args.containsKey("publicSplitPrefixReplay"))
        val entry = LocalModelCatalog.entries.single { it.release.id == id }
        val release = entry.release
        check(entry.openForDownloads)
        check(models.store.installed(release.id) == null)
        val directory = context.noBackupFilesDir.resolve("local-models/${release.id}")
        fun staged() = directory.listFiles().orEmpty().filter { it.name.startsWith("staging-") }.singleOrNull()
        check(directory.listFiles()?.isEmpty() != false && !context.noBackupFilesDir.resolve("local-model-cpu-probe").exists())
        val download = context.getString(R.string.local_model_download_named, entry.name)
        val resume = context.getString(R.string.local_model_resume_named, entry.name)
        val installed = context.getString(R.string.local_model_remove_named, entry.name)
        fun signal(event: String, bytes: Long) = instrumentation.sendStatus(2, android.os.Bundle().apply {
            putString("model_network_event", event)
            putLong("model_progress_bytes", bytes)
        })
        page(entry.chat == null).use { scenario ->
            var retained = 0L
            var partial: java.io.File? = null
            var nextReport = 128L * 1024 * 1024
            val deadline = SystemClock.elapsedRealtime() + 60 * 60_000L
            repeat(7) { attempt ->
                val action = if (retained == 0L) download else resume
                press { it.contentDescription == action }
                assertFalse(models.isInstalled(release.id))
                assertTrue(staged() == partial)
                signal("confirm", retained)
                confirmScreenChoice(scenario, true, if (retained == 0L) R.string.local_model_accept_download
                    else R.string.local_model_accept_resume, directOnly = id == SpeechModels.TINY)
                var retryable = false
                await(deadline - SystemClock.elapsedRealtime()) {
                    val received = staged()?.listFiles().orEmpty().sumOf { it.length() }
                    if (received >= nextReport) {
                        signal("progress", received)
                        nextReport += 128L * 1024 * 1024
                    }
                    onMain {
                        val buttons = views().filterIsInstance<Button>().filter { it.isEnabled }
                        if (models.isInstalled(release.id)) return@onMain buttons.any { it.contentDescription == installed }
                        if (buttons.none { it.contentDescription == resume || it.contentDescription == download }) {
                            return@onMain false
                        }
                        retryable = views().filterIsInstance<TextView>().any {
                            it.text == context.getString(R.string.local_model_download_timed_out) ||
                                it.text == context.getString(R.string.local_model_source_unavailable)
                        }
                        check(retryable) { "Non-network failure: ${downloadFailure()}" }
                        true
                    }
                }
                assertScreenChoice(scenario, false)
                if (!retryable) {
                    assertTrue(directory.listFiles().orEmpty().none { it.name.startsWith("staging-") })
                    verifyInstalledFiles(entry)
                    signal("installed", release.downloadBytes)
                    if (args.getString("keepPublicModel") != "true") delete(entry)
                    return@use
                }
                val previous = partial
                partial = staged()
                val bytes = partial?.listFiles().orEmpty().sumOf { it.length() }
                signal("interrupted", bytes)
                check(bytes in retained until release.downloadBytes && (previous == null || previous == partial))
                retained = bytes
                check(attempt < 6 && SystemClock.elapsedRealtime() + 5_000 < deadline) { "Network retry budget exhausted" }
                SystemClock.sleep(5_000)
            }
        }
    }

    @Test fun confirmCancelAndInstallReviewedModelFromSettings() {
        val id = InstrumentationRegistry.getArguments().getString("publicModelDownloadId")
        assumeTrue(id != null)
        val entry = LocalModelCatalog.entries.single { it.release.id == id }
        assertTrue(entry.openForDownloads)
        check(models.store.installed(entry.release.id) == null) { "Use a clean emulator without this model" }
        val relay = InstrumentationRegistry.getArguments().getString("publicModelRelay")
        val route = GitHubRoute.entries.single { it.relay == relay }
        fun confirm() {
            if (entry.release.id == SpeechModels.TINY) {
                check(route == GitHubRoute.DIRECT)
                checkDirectOnly()
            } else {
                checkFreshChoice()
                chooseRoute(route)
            }
            press { it.text == context.getString(R.string.local_model_accept_download) }
        }
        page(entry.chat == null).use {
            val download = context.getString(R.string.local_model_download_named, entry.name)
            val cancel = context.getString(R.string.local_model_cancel_named, entry.name)
            val resume = context.getString(R.string.local_model_resume_named, entry.name)
            var percent = 0
            fun checkStillDownloading() {
                var failure: String? = null
                instrumentation.runOnMainSync {
                    percent = maxOf(percent, views().filterIsInstance<LinearProgressIndicator>()
                        .maxOfOrNull { it.progress } ?: 0)
                    if (views().any { it.isEnabled && (it.contentDescription == download || it.contentDescription == resume) } &&
                        !models.isInstalled(entry.release.id)) {
                        failure = downloadFailure()
                    }
                }
                check(failure == null) { "Settings reported $failure at $percent%" }
            }
            press { button -> button.contentDescription == download }
            assertFalse(models.isInstalled(entry.release.id))
            confirm()
            await(120_000) {
                checkStillDownloading()
                percent in 1..99
            }
            press { button -> button.contentDescription == cancel }
            await(20_000) { onMain { views().filterIsInstance<Button>().any { it.isEnabled && it.contentDescription == download } } }
            assertFalse(models.isInstalled(entry.release.id))
            percent = 0
            press { button -> button.contentDescription == download }
            confirm()
            await(46 * 60_000L) {
                checkStillDownloading()
                models.isInstalled(entry.release.id)
            }
            verifyInstalledFiles(entry)
            val keep = InstrumentationRegistry.getArguments().getString("keepPublicModel") == "true"
            if (!keep) delete(entry)
        }
    }

    private fun verifyInstalledFiles(entry: LocalModelEntry) {
        checkNotNull(models.store.acquire(entry.release.id) { false }).use { lease ->
            assertTrue(lease.release == entry.release)
            assertTrue(lease.files.map { it.name to it.length() } == entry.release.files.map { it.name to it.bytes })
        }
    }

    private fun downloadFailure(): String {
        val reasons = mapOf(
            R.string.local_model_download_timed_out to "a download timeout",
            R.string.local_model_source_unavailable to "an unavailable source",
            R.string.local_model_verification_failed to "a verification failure",
            R.string.local_model_no_space to "insufficient storage",
            R.string.local_model_download_failed to "an installation failure",
            R.string.local_model_download_cancelled to "cancellation",
        )
        return reasons.entries.firstOrNull { (id, _) ->
            val expected = context.getString(id)
            views().filterIsInstance<TextView>().any { it.text.toString() == expected }
        }?.value ?: "an unexpected stop"
    }

    private fun delete(entry: LocalModelEntry) {
        press { it.contentDescription == context.getString(R.string.local_model_remove_named, entry.name) }
        press { it.text == context.getString(R.string.local_model_remove) && it.contentDescription == null }
        await(20_000) { !models.isInstalled(entry.release.id) }
        assertTrue(models.store.acquire(entry.release.id) { false } == null)
    }

    private fun press(match: (Button) -> Boolean) {
        await(10_000) {
            onMain { views().filterIsInstance<Button>().firstOrNull { it.isEnabled && match(it) }?.performClick() == true }
        }
    }

    private fun views(): Sequence<View> = WindowInspector.getGlobalWindowViews().asSequence().flatMap { walk(it) }

    private fun walk(view: View): Sequence<View> = sequence {
        if (!view.isShown) return@sequence
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(walk(view.getChildAt(index)))
    }

    private fun onMain(block: () -> Boolean): Boolean {
        var result = false
        instrumentation.runOnMainSync { result = block() }
        return result
    }

    private fun await(timeoutMs: Long, predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for model settings" }
            SystemClock.sleep(100)
        }
    }
}
