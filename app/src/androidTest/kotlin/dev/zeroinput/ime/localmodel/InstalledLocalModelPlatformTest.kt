package dev.zeroinput.ime.localmodel

import android.app.ActivityManager
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiStreamEvent
import dev.zeroinput.ai.api.LocalTextRequest
import dev.zeroinput.ime.InputPipelineTest
import dev.zeroinput.ime.ZeroInputApplication
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Explicit, offline, fixed public inputs only. No fixture import or changes to settings and history. */
@RunWith(AndroidJUnit4::class)
class InstalledLocalModelPlatformTest {
    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun compareTypingDuringGeneration() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicLocalTyping") == "true")
        val entry = LocalModelCatalog.entries.single {
            it.chat != null && it.release.id == args.getString("localModelTextId")
        }
        InstalledTextProbe().compareTyping(entry)
    }

    @Test fun measureInstalledTextModel() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicInstalledModelBenchmark") == "true")
        val entry = LocalModelCatalog.entries.single {
            it.chat != null && it.release.id == args.getString("localModelTextId")
        }
        InstalledTextProbe().measure(entry, args.getString("publicRepeatPolish") == "true")
    }
}

internal class InstalledTextProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph
    private val models get() = graph.localModels

    private fun requireInstalled(entry: LocalModelEntry) {
        val id = entry.release.id
        check(models.worker.activeModelId() == null)
        check(models.store.installed(id)?.fingerprint == entry.release.fingerprint) { "Install the current model first" }
        val refreshed = CountDownLatch(1)
        models.observe { refreshed.countDown() }.use {
            models.refresh()
            if (!models.isInstalled(id)) check(refreshed.await(15, TimeUnit.SECONDS))
            check(models.isInstalled(id))
        }
    }

    fun compareTyping(entry: LocalModelEntry, emulatorFixture: Boolean = false) {
        requireOffline()
        checkThermalStatus()
        val settings = graph.settings
        check(settings.learningEnabled && !settings.incognitoMode && settings.lastLanguagePackKey == null)
        val choices = settings.assistantModel.selection to settings.keyboardModel.selection
        requireInstalled(entry)
        val id = entry.release.id
        InputPipelineTest().compareLocalTyping(emulatorFixture) { measureKeys ->
            requireOffline()
            checkThermalStatus()
            val request = LocalTextRequest(id, AiAction.ASK, "请详细介绍四季的变化，每个季节写一段。")
            val firstEvent = CountDownLatch(1)
            var generating = false
            val released = CountDownLatch(1)
            val worker = models.worker
            var cancelled = false
            check(worker.activeModelId() == null)
            worker.observeUsage { if (worker.activeModelId() == null) released.countDown() }.use {
                val handle = models.generate(request) { event ->
                    when (event) {
                        AiStreamEvent.LocalGenerating -> generating = true
                        AiStreamEvent.Cancelled -> cancelled = true
                        else -> Unit
                    }
                    firstEvent.countDown()
                }
                try {
                    check(firstEvent.await(120, TimeUnit.SECONDS) && generating)
                    check(worker.activeModelId() == id)
                    measureKeys()
                    check(worker.activeModelId() == id)
                } finally {
                    handle.cancel()
                    check(released.await(10, TimeUnit.SECONDS))
                }
                check(cancelled && worker.activeModelId() == null)
            }
        }
        requireOffline()
        check(choices == (settings.assistantModel.selection to settings.keyboardModel.selection))
        check(models.store.installed(id)?.fingerprint == entry.release.fingerprint)
        instrumentation.sendStatus(0, Bundle().apply {
            putString("typing_model_id", id)
            putString("typing_fingerprint", entry.release.fingerprint)
        })
    }

    fun measure(entry: LocalModelEntry, repeatPolish: Boolean) {
        val id = entry.release.id
        requireOffline()
        if (repeatPolish) checkThermalStatus()
        val settings = graph.settings
        val choices = settings.assistantModel.selection to settings.keyboardModel.selection
        requireInstalled(entry)
        System.loadLibrary("zeroinput_local_inference")
        // Reject an ordinary Debug APK before entering the worker's notification callback.
        check(PublicLocalTextTiming.start())
        check(PublicLocalTextTiming.finish() == null)
        val ram = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(ram)
        instrumentation.sendStatus(0, Bundle().apply {
            putString("installed_model_id", id)
            putString("installed_fingerprint", entry.release.fingerprint)
            putLong("installed_total_ram_bytes", ram.totalMem)
        })
        val question = LocalTextRequest(id, AiAction.ASK, "中国的首都是哪里？")
        runRequest("installed_first", question) { "北京" in it }
        if (repeatPolish) checkThermalStatus()
        runRequest("installed_stop", LocalTextRequest(id, AiAction.ASK, "请详细介绍四季的变化。"), stop = true)
        if (repeatPolish) checkThermalStatus()
        runRequest("installed_retry", question) { "北京" in it }
        val polish = LocalTextRequest(id, AiAction.POLISH, "我们定在星期五上午9点在河畔图书馆见面。")
        repeat(if (repeatPolish) 5 else 1) { index ->
            if (repeatPolish) checkThermalStatus()
            val label = if (index == 0) "installed_polish" else "installed_polish${index + 1}"
            runRequest(label, polish) {
                "河畔图书馆" in it && ('9' in it || '九' in it)
            }
        }
        requireOffline()
        check(models.store.installed(id)?.fingerprint == entry.release.fingerprint)
        check(choices == (settings.assistantModel.selection to settings.keyboardModel.selection))
    }

    private fun checkThermalStatus() {
        check(Build.VERSION.SDK_INT >= 29) { "Repeated measurements require Android 10 or later" }
        val power = checkNotNull(context.getSystemService(PowerManager::class.java))
        check(power.currentThermalStatus in PowerManager.THERMAL_STATUS_NONE until PowerManager.THERMAL_STATUS_SEVERE) {
            "Stop repeated measurements and let the device cool"
        }
    }

    private fun requireOffline() {
        val command = instrumentation.uiAutomation.executeShellCommand("dumpsys connectivity")
        check(ParcelFileDescriptor.AutoCloseInputStream(command).bufferedReader().useLines { lines ->
            lines.any { it.trim() == "Active default network: none" }
        }) { "Disconnect the test device first" }
        val config = graph.aiConfiguration.read()
        check(config.enabled && !config.networkAllowed && graph.settings.localAiEnabled) { "Enable only local AI" }
    }

    private fun runRequest(
        name: String,
        request: LocalTextRequest,
        stop: Boolean = false,
        accept: (String) -> Boolean = { false },
    ) {
        requireOffline()
        samplePublicModel(name) { report ->
            val generating = CountDownLatch(1)
            val released = CountDownLatch(1)
            var accepted = false
            var started = false
            var timing: LongArray? = null
            var releasedAt = 0L
            // Both usage callbacks run on the inference thread. Keep the thread-local probe
            // on that thread, outside the lease, and wait for native teardown even on stop.
            val worker = models.worker
            check(worker.activeModelId() == null)
            worker.observeUsage {
                if (worker.activeModelId() == request.modelId) {
                    started = PublicLocalTextTiming.start()
                } else if (worker.activeModelId() == null) {
                    if (started) timing = PublicLocalTextTiming.finish()
                    releasedAt = SystemClock.elapsedRealtimeNanos()
                    released.countDown()
                }
            }.use {
                val submittedNanos = PublicLocalTextTiming.nowNanos()
                val handle = models.generate(request) { event ->
                    when (event) {
                        AiStreamEvent.LocalGenerating -> generating.countDown()
                        AiStreamEvent.Cancelled -> accepted = stop
                        is AiStreamEvent.Completed -> accepted = !stop && accept(event.text)
                        else -> accepted = false
                    }
                }
                try {
                    if (stop) {
                        check(generating.await(120, TimeUnit.SECONDS))
                        SystemClock.sleep(100)
                        val start = SystemClock.elapsedRealtimeNanos()
                        handle.cancel()
                        check(released.await(10, TimeUnit.SECONDS) && releasedAt >= start)
                        report.putLong("installed_cancel_to_release_us", (releasedAt - start) / 1_000)
                    } else check(released.await(125, TimeUnit.SECONDS))
                    check(started && accepted && generating.count == 0L && worker.activeModelId() == null)
                    if (stop) check(timing == null)
                    else PublicLocalTextTiming.addMetrics(report, name, checkNotNull(timing), submittedNanos)
                } finally {
                    if (released.count != 0L) {
                        handle.cancel()
                        check(released.await(10, TimeUnit.SECONDS))
                    }
                }
            }
        }
    }
}
