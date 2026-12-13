package dev.zeroinput.ime.localmodel

import android.os.Bundle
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

    @Test fun shortAndLongPromptsReserveTheWholeReplyBudget() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("localModelTextTiming") == "true" &&
            args.getString("localModelTextId") == LocalModelCatalog.QWEN_06_ID)
        val id = LocalModelCatalog.QWEN_06_ID
        val spec = LocalModelCatalog.entries.single { it.release.id == id }.release.files.single()
        val model = fixture(spec.name, spec.bytes, spec.sha256)
        val runtime = LlamaTextRuntime()
        // The pinned Qwen tokenizer encodes each repeated " a" as one token.
        for ((index, repeats) in listOf(0, 300, 850, 1350).withIndex()) {
            val request = LocalTextRequest(id, AiAction.ASK,
                "Sample:" + " a".repeat(repeats) + "\nWhat is the capital of France? Answer in one word.")
            val report = Bundle()
            val result = PublicLocalTextTiming.measure({
                runtime.generate(model, LocalChatTemplate.QWEN3, request, LocalModelExecutor.Task(id))
            }) { PublicLocalTextTiming.addMetrics(report, "capacity", it) }
            assertTrue(!result.isNullOrBlank())
            assertEquals(512L * (index + 1), report.getLong("capacity_context_tokens"))
            instrumentation.sendStatus(0, report)
        }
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

    @Test fun firstTokenTimingIncludesPreloadOnlyForSubmittedRequests() {
        val timing = longArrayOf(50_000, 125_800, 70_000, 3, 12, 512, 9_000_750)
        val report = Bundle()
        PublicLocalTextTiming.addMetrics(report, "probe", timing, submittedNanos = 8_000_000)
        assertEquals(50L, report.getLong("probe_load_us"))
        assertEquals(125L, report.getLong("probe_first_token_us"))
        assertEquals(1_000L, report.getLong("probe_before_load_us"))
        assertEquals(1_126L, report.getLong("probe_request_to_first_token_us"))
        PublicLocalTextTiming.addMetrics(report, "direct", timing)
        assertTrue(!report.containsKey("direct_request_to_first_token_us"))
        for (invalid in listOf(timing.copyOf(6), timing.copyOf().also { it[6] = 7_999_999 })) {
            val failure = runCatching { PublicLocalTextTiming.addMetrics(Bundle(), "bad", invalid, 8_000_000) }
            assertTrue(failure.exceptionOrNull() is IllegalStateException)
        }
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
        val samples = readPublicLocalModelPcm(wave)
        val text = DictationCaptureResult.Audio(samples, samples.size).use { audio ->
            sample("sensevoice_mandarin") {
                SenseVoiceRuntime().transcribe(listOf(model, tokens), audio, LocalModelExecutor.Task("sensevoice-2024"))
            }
        }
        assertEquals("开放时间早上9点至下午5点。", text)
        assertTrue(samples.all { it == 0.toShort() })
    }

    @Test fun longSilentEdgesKeepThePublicMandarinTranscript() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModelSpeechProbe") == "true")
        val model = fixture("model.int8.onnx", 239_233_841L,
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51")
        val tokens = fixture("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc")
        val wave = fixture("zh.wav", 178_988L, "b77f1794fe374a0ba1ee1dc458bfaf9349496cbbfc32780c50ba3c5a7ad8e373")
        val files = listOf(model, tokens)
        for (before in listOf(0, 12, 24)) {
            val pcm = paddedRecording(wave, before * DICTATION_SAMPLE_RATE, (24 - before) * DICTATION_SAMPLE_RATE)
            checkTranscript(files, pcm, "sensevoice_silent_edges_$before", "开放时间早上9点至下午5点。")
        }
    }

    @Test fun quietMandarinRetainsTheRawModelResultAndBothTimes() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModelSpeechProbe") == "true")
        val files = listOf(
            fixture("model.int8.onnx", 239_233_841L, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
            fixture("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
        )
        val wave = fixture("zh.wav", 178_988L, "b77f1794fe374a0ba1ee1dc458bfaf9349496cbbfc32780c50ba3c5a7ad8e373")
        val quiet = readPublicLocalModelPcm(wave)
        for (i in quiet.indices) quiet[i] = (quiet[i] / 8).toShort()
        // The graph itself can change a character at this volume. Compare with identical ungated PCM.
        val baseline = DictationCaptureResult.Audio(quiet.copyOf(), quiet.size).use {
            SenseVoiceRuntime().transcribe(files, it, LocalModelExecutor.Task(LocalModelCatalog.DICTATION_ID))
        }
        assertTrue(baseline?.endsWith("时间早上9点至下午5点。") == true)
        checkTranscript(files, quiet, "sensevoice_quiet_mandarin", checkNotNull(baseline))
    }

    private fun paddedRecording(wave: File, before: Int, after: Int): ShortArray {
        val pcm = readPublicLocalModelPcm(wave)
        return ShortArray(before + pcm.size + after).also {
            pcm.copyInto(it, before)
            pcm.fill(0)
        }
    }

    @Test fun reviewedSpeechSamplesPassThroughTheAndroidCaptureGate() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModelSpeechVariants") == "true")
        val model = fixture("model.int8.onnx", 239_233_841L,
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51")
        val tokens = fixture("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc")
        val mandarin = fixture("zh-noise.wav", 178_988L, "9eef1dfce21cd34bd16e7c6b25b87282efba691ac7f1b52474d4c3470de72c0f")
        val cantonese = fixture("2024-07-17-yue.wav", 164_780L, "0960b2db54ae202071d250e6462fbf74a3c863f0e3e7f01273e4939c996875a0")
        val silence = fixture("silence.wav", 64_044L, "20eaebffe1816e0ffa6f7f854f5ef4ea80d5349faaf0ce1fec1b713e7fde58fa")
        assertSame(DictationCaptureResult.NoSpeech, capturePcm(readPublicLocalModelPcm(silence)))
        val files = listOf(model, tokens)
        val zh = "开放时间早上9点至下午5点。"
        val yue = "呢几个字都表达唔到我想讲嘅意思。"
        checkTranscript(files, readPublicLocalModelPcm(mandarin), "sensevoice_mandarin_noise", zh)
        checkTranscript(files, readPublicLocalModelPcm(cantonese), "sensevoice_cantonese", yue)
        checkTranscript(files, paddedRecording(mandarin, 21_327, 321_081), "sensevoice_noise_edges", zh)
        checkTranscript(files, paddedRecording(cantonese, 297_411, 16_357), "sensevoice_cantonese_edges", yue)
    }

    private fun checkTranscript(files: List<File>, pcm: ShortArray, caseId: String, expected: String) {
        val capture = capturePcm(pcm) as DictationCaptureResult.Audio
        val text = capture.use {
            sample(caseId) { SenseVoiceRuntime().transcribe(files, it, LocalModelExecutor.Task(LocalModelCatalog.DICTATION_ID)) }
        }
        assertTrue(caseId, expected == text)
        assertTrue(capture.samples.all { it == 0.toShort() })
    }

    private fun capturePcm(pcm: ShortArray): DictationCaptureResult {
        val hold = DictationHold { 0L }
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

    private fun sample(name: String, text: Boolean = false, run: () -> String?): String? =
        samplePublicModel(name) { report ->
            if (text && InstrumentationRegistry.getArguments().getString("localModelTextTiming") == "true") {
                PublicLocalTextTiming.measure(run) { PublicLocalTextTiming.addMetrics(report, name, it) }
            } else run()
        }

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
}

internal fun readPublicLocalModelPcm(file: File): ShortArray {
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
