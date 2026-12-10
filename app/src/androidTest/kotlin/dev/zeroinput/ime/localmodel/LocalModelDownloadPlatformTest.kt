package dev.zeroinput.ime.localmodel

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class LocalModelDownloadPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val models = (context.applicationContext as ZeroInputApplication).graph.localModels

    @Test fun reviewedSpeechTokenTableIsReachableOverDeviceHttps() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicSpeechSourceProbe") == "true")
        val entry = LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }
        val source = checkNotNull(entry.source)
        val file = entry.release.files.single { it.name == "tokens.txt" }
        val transfer = LocalModelTransfer()
        val data = LocalModelDownloadTransport().open(source, file, transfer).use { it.readBytes() }
        assertTrue(data.size.toLong() == file.bytes)
        assertTrue(MessageDigest.getInstance("SHA-256").digest(data).modelHex() == file.sha256)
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
        val entry = LocalModelCatalog.entries.single { it.release.id == id }
        val source = checkNotNull(entry.source).also { check(it.projectRelease) }
        val files = entry.release.files
        check(files.size == hashes.size)
        val transport = LocalModelDownloadTransport()
        for ((file, expected) in files.zip(hashes)) {
            val sample = ByteArray(64 * 1024)
            DataInputStream(transport.open(source, file, LocalModelTransfer())).use { it.readFully(sample) }
            assertTrue(MessageDigest.getInstance("SHA-256").digest(sample).modelHex() == expected)
        }
    }

    @Test fun offlineDownloadShowsNetworkFailureAndLeavesAConfirmedRetryAvailable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicSpeechOfflineProbe") == "true")
        val connectivity = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("dumpsys connectivity"),
        ).bufferedReader().use { it.readText() }
        check("Active default network: none" in connectivity) { "Test requires an offline emulator" }
        val speech = LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }
        assertTrue(speech.openForDownloads)
        check(models.store.installed(speech.release.id) == null) { "Use a clean emulator without this model" }
        val networkFailure = context.getString(R.string.local_model_source_unavailable)
        ActivityScenario.launch(LocalModelSettingsActivity::class.java).use {
            press { it.contentDescription == context.getString(R.string.local_model_download_named, speech.name) }
            press { it.text == context.getString(R.string.local_model_accept_download) }
            await(25_000) { onMain { views().filterIsInstance<TextView>().any { it.text == networkFailure } } }
            assertFalse(models.isInstalled(speech.release.id))
            assertTrue(models.store.installed(speech.release.id) == null)
            press { it.contentDescription == context.getString(R.string.local_model_download_named, speech.name) }
            await(10_000) { onMain { views().filterIsInstance<Button>().any {
                it.isEnabled && it.text == context.getString(R.string.local_model_accept_download)
            } } }
            assertFalse(models.isInstalled(speech.release.id))
        }
    }

    @Test fun confirmCancelAndInstallReviewedModelFromSettings() {
        val id = InstrumentationRegistry.getArguments().getString("publicModelDownloadId")
        assumeTrue(id != null)
        val entry = LocalModelCatalog.entries.single { it.release.id == id }
        assertTrue(entry.openForDownloads)
        check(models.store.installed(entry.release.id) == null) { "Use a clean emulator without this model" }
        ActivityScenario.launch(LocalModelSettingsActivity::class.java).use {
            val download = context.getString(R.string.local_model_download_named, entry.name)
            val cancel = context.getString(R.string.local_model_cancel_named, entry.name)
            press { button -> button.contentDescription == download }
            assertFalse(models.isInstalled(entry.release.id))
            press { button -> button.text == context.getString(R.string.local_model_accept_download) }
            val zero = context.getString(R.string.local_model_download_progress, 0)
            val prefix = zero.substringBefore('0')
            await(120_000) {
                onMain { views().filterIsInstance<TextView>().any { prefix in it.text && zero !in it.text } }
            }
            press { button -> button.contentDescription == cancel }
            await(20_000) { onMain { views().filterIsInstance<Button>().any { it.isEnabled && it.contentDescription == download } } }
            assertFalse(models.isInstalled(entry.release.id))
            press { button -> button.contentDescription == download }
            press { button -> button.text == context.getString(R.string.local_model_accept_download) }
            await(15 * 60_000L) { models.isInstalled(entry.release.id) }
            models.store.acquire(entry.release.id) { false }.use { lease ->
                assertTrue(lease?.files?.map { it.length() } == entry.release.files.map { it.bytes })
            }
            val keep = InstrumentationRegistry.getArguments().getString("keepPublicModel") == "true"
            if (!keep) delete(entry)
        }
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
