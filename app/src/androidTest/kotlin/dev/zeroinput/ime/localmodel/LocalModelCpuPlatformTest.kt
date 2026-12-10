package dev.zeroinput.ime.localmodel

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.LocalTextRequest
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.model.RobertaMiniScorer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal fun awaitMappedModel(file: File, timeoutMillis: Long = 25_000) {
    // The version directory and filename identify the mapping across Android data path aliases.
    val pathSuffix = "/${checkNotNull(file.parentFile).name}/${file.name}"
    val end = SystemClock.elapsedRealtime() + timeoutMillis
    while (File("/proc/self/maps").useLines { lines -> lines.none { it.endsWith(pathSuffix) } }) {
        check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for the public model mapping" }
        SystemClock.sleep(30)
    }
}

/** Opt-in public fixtures supplied to the sandbox before the test. Weights never enter either APK. */
@RunWith(AndroidJUnit4::class)
class LocalModelCpuPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixtureRoot get() = instrumentation.targetContext.noBackupFilesDir.resolve("local-model-cpu-probe")

    @Test fun expandedRuntimePreservesMiniNumerics() {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val resources = graph.publicResources
        val mini = resources.list().single { it.pack.id == "mini-int8" }
        assumeTrue(mini.bundled || mini.downloaded)
        resources.setEnabled(mini.pack.id, true)
        try {
            RobertaMiniScorer(resources).use { scorer ->
                val scores = checkNotNull(scorer.score("我买了一件新".toCharArray(),
                    arrayOf("衣服".toCharArray(), "依附".toCharArray())) { false })
                assertArrayEquals(floatArrayOf(-2.2595852f, -14.597835f), scores, .025f)
            }
        } finally { resources.setEnabled(mini.pack.id, mini.enabled) }
    }

    @Test fun reviewedTextModelAnswersAndPolishesInTheAppProcess() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("localModelTextProbe") == "true")
        val id = arguments.getString("localModelTextId") ?: "qwen3-0-6b"
        val entry = LocalModelCatalog.entries.single { it.release.id == id }
        val template = checkNotNull(entry.chat)
        val files = entry.release.files.map { fixture(it.name, it.bytes, it.sha256) }
        GgufMetadata.verify(files, if (template == LocalChatTemplate.QWEN3) "qwen3" else "phi3")
        val model = files.first()
        val runtime = LlamaTextRuntime()
        val question = LocalTextRequest(id, AiAction.ASK, "What is the capital of France?")
        val answer = sample("local_question", text = true) { runtime.generate(model, template, question, LocalModelExecutor.Task(id)) }
        assertTrue(answer?.contains("Paris", ignoreCase = true) == true)
        val polish = LocalTextRequest(id, AiAction.POLISH, "Please polish: We will meet at 9 a.m. on Friday at Riverside Library.")
        val revised = sample("local_polish", text = true) { runtime.generate(model, template, polish, LocalModelExecutor.Task(id)) }
        assertNotNull(revised)
        assertTrue(revised!!.contains("Friday") && revised.contains("Riverside Library") && '9' in revised)
        if (arguments.getString("localModelChineseProbe") == "true") checkChineseText(model, template, id)
    }

    private fun checkChineseText(model: File, template: LocalChatTemplate, id: String) {
        val runtime = LlamaTextRuntime()
        val question = LocalTextRequest(id, AiAction.ASK, "中国的首都是哪里？")
        val answer = sample("local_question_zh", text = true) { runtime.generate(model, template, question, LocalModelExecutor.Task(id)) }
        assertTrue(answer?.contains("北京") == true)
        val polish = LocalTextRequest(id, AiAction.POLISH, "我们定在星期五上午9点在河畔图书馆见面。")
        val revised = sample("local_polish_zh", text = true) { runtime.generate(model, template, polish, LocalModelExecutor.Task(id)) }.orEmpty()
        val place = "河畔图书馆" in revised
        val morning = listOf("上午", "早上", "早晨").any(revised::contains)
        val hour = '9' in revised || '九' in revised
        val weekday = listOf("周五", "星期五", "礼拜五").any(revised::contains)
        assertTrue("Chinese polish retained place=$place, morning=$morning, hour=$hour, weekday=$weekday",
            place && morning && hour && weekday)
    }

    @Test fun publicTimingProbeClosesWhenModelLoadFails() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModelTextTiming") == "true")
        val missing = File(fixtureRoot, "missing-for-public-timing-probe.gguf")
        assertTrue(!missing.exists())
        val id = "qwen3-0-6b"
        val request = LocalTextRequest(id, AiAction.ASK, "What is the capital of France?")
        repeat(2) {
            val answer = PublicLocalTextTiming.measure({
                LlamaTextRuntime().generate(missing, LocalChatTemplate.QWEN3, request, LocalModelExecutor.Task(id))
            }) { error("A failed model load returned completed metrics") }
            assertNull(answer)
        }
    }

    @Test fun installedSenseVoiceTranscribesPublicMandarinWithPunctuation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModelSpeechProbe") == "true")
        val model = fixture("model.int8.onnx", 239_233_841L,
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51")
        val tokens = fixture("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc")
        val wave = fixture("zh.wav", 178_988L, "b77f1794fe374a0ba1ee1dc458bfaf9349496cbbfc32780c50ba3c5a7ad8e373")
        val samples = readPcm(wave)
        val text = DictationCaptureResult.Audio(samples, samples.size).use { audio ->
            sample("sensevoice_mandarin") {
                SenseVoiceRuntime().transcribe(listOf(model, tokens), audio, LocalModelExecutor.Task("sensevoice-2024"))
            }
        }
        assertEquals("开放时间早上9点至下午5点。", text)
        assertTrue(samples.all { it == 0.toShort() })
    }

    @Test fun reviewedSpeechSamplesPassThroughTheAndroidCaptureGate() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModelSpeechVariants") == "true")
        val model = fixture("model.int8.onnx", 239_233_841L,
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51")
        val tokens = fixture("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc")
        val mandarin = fixture("zh-noise.wav", 178_988L, "9eef1dfce21cd34bd16e7c6b25b87282efba691ac7f1b52474d4c3470de72c0f")
        val cantonese = fixture("2024-07-17-yue.wav", 164_780L, "0960b2db54ae202071d250e6462fbf74a3c863f0e3e7f01273e4939c996875a0")
        val silence = fixture("silence.wav", 64_044L, "20eaebffe1816e0ffa6f7f854f5ef4ea80d5349faaf0ce1fec1b713e7fde58fa")
        assertSame(DictationCaptureResult.NoSpeech, capturePcm(silence))
        checkTranscript(listOf(model, tokens), mandarin, "sensevoice_mandarin_noise", "开放时间早上9点至下午5点。")
        checkTranscript(listOf(model, tokens), cantonese, "sensevoice_cantonese", "呢几个字都表达唔到我想讲嘅意思。")
    }

    private fun checkTranscript(files: List<File>, wave: File, caseId: String, expected: String) {
        val capture = capturePcm(wave) as DictationCaptureResult.Audio
        val text = capture.use {
            sample(caseId) { SenseVoiceRuntime().transcribe(files, it, LocalModelExecutor.Task(LocalModelCatalog.DICTATION_ID)) }
        }
        assertEquals(expected, text)
        assertTrue(capture.samples.all { it == 0.toShort() })
    }

    private fun capturePcm(wave: File): DictationCaptureResult {
        val hold = DictationHold { 0L }
        val pcm = readPcm(wave)
        val source = object : DictationMicrophone {
            private var position = 0
            override fun start() = Unit
            override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
                val count = minOf(pcm.size - position, maximum)
                if (count == 0) hold.release()
                pcm.copyInto(samples, offset, position, position + count)
                position += count
                return count
            }
            override fun close() { pcm.fill(0) }
        }
        return DictationCapture { source }.record(hold) { true }
    }

    private fun sample(name: String, text: Boolean = false, run: () -> String?): String? {
        val report = Bundle()
        val measureText = text && InstrumentationRegistry.getArguments().getString("localModelTextTiming") == "true"
        val baseline = processPssKiB()
        val finished = CountDownLatch(1)
        var peak = baseline
        var samples = 0
        val sampler = thread(name = "public-model-memory-probe", isDaemon = true) {
            while (!finished.await(200, TimeUnit.MILLISECONDS)) {
                peak = maxOf(peak, processPssKiB())
                samples++
            }
        }
        val start = SystemClock.elapsedRealtime()
        val (result, elapsed) = try {
            val result = if (measureText) PublicLocalTextTiming.measure(run) { PublicLocalTextTiming.addMetrics(report, name, it) }
                else run()
            result to (SystemClock.elapsedRealtime() - start)
        } finally {
            finished.countDown()
            sampler.join(2_000)
            check(!sampler.isAlive) { "Public model memory probe did not stop" }
        }
        val after = processPssKiB()
        instrumentation.sendStatus(0, report.apply {
            putLong("${name}_ms", elapsed)
            putInt("${name}_pss_kb", after)
            putInt("${name}_baseline_pss_kib", baseline)
            putInt("${name}_peak_sampled_pss_kib", maxOf(peak, after))
            putInt("${name}_inference_pss_samples", samples)
        })
        return result
    }

    private fun processPssKiB(): Int = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss

    private fun fixture(name: String, bytes: Long, sha256: String): File = fixtureRoot.resolve(name).also { file ->
        assertEquals(bytes, file.length())
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val length = input.read(buffer)
                if (length < 0) break
                digest.update(buffer, 0, length)
            }
        }
        assertEquals(sha256, digest.digest().modelHex())
    }

    private fun readPcm(file: File): ShortArray {
        val wave = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(wave.getShort(22).toInt() == 1 && wave.getInt(24) == DICTATION_SAMPLE_RATE && wave.getShort(34).toInt() == 16)
        var offset = 12
        while (offset + 8 <= wave.limit()) {
            val size = wave.getInt(offset + 4)
            require(size >= 0 && size <= wave.limit() - offset - 8)
            if (wave.getInt(offset) == 0x61746164) {
                wave.position(offset + 8)
                return ShortArray(size / 2).also { wave.asShortBuffer().get(it) }
            }
            offset += 8 + size + size % 2
        }
        error("Missing public audio fixture data")
    }
}
