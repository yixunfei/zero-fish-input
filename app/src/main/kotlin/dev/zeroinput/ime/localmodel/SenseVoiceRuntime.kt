package dev.zeroinput.ime.localmodel

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.util.concurrent.CompletableFuture
import java.util.function.Function

internal class SenseVoiceFeatures {
    fun compute(audio: DictationCaptureResult.Audio): FloatArray? {
        System.loadLibrary("zeroinput_local_inference")
        return nativeExtract(audio.samples, audio.sampleCount)
    }

    private external fun nativeExtract(samples: ShortArray, sampleCount: Int): FloatArray?

    /** Only valid during this call. Never retain the buffer or a tensor backed by it. */
    fun withScores(rows: Int, read: Function<ByteBuffer, String?>): String? {
        System.loadLibrary("zeroinput_local_inference")
        return nativeWithScores(rows, read)
    }

    private external fun nativeWithScores(rows: Int, read: Function<ByteBuffer, String?>): String?
}

/** Worker-owned recognizer for the reviewed 2024 CPU graph. */
internal class SenseVoiceRuntime(private val features: SenseVoiceFeatures = SenseVoiceFeatures()) {
    fun transcribe(files: List<File>, audio: DictationCaptureResult.Audio, task: LocalModelExecutor.Task): String? =
        prepare(files, task)?.use { it.transcribe(audio) }

    fun prepare(files: List<File>, task: LocalModelExecutor.Task): Prepared? {
        require(files.map { it.name } == listOf("model.int8.onnx", "tokens.txt"))
        if (task.cancelled) return null
        val tokens = readTokens(files[1])
        if (task.cancelled) return null
        val environment = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL)
        val options = OrtSession.SessionOptions()
        var transferred = false
        try {
            options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL)
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            if (task.cancelled) return null
            val session = environment.createSession(files[0].absolutePath, options)
            return Prepared(environment, options, session, tokens, task).also { transferred = true }
        } finally { if (!transferred) options.close() }
    }

    inner class Prepared(
        private val environment: OrtEnvironment,
        private val options: OrtSession.SessionOptions,
        private val session: OrtSession,
        private val tokens: List<String>,
        private val task: LocalModelExecutor.Task,
    ) : PreparedDictation {
        override fun transcribe(audio: DictationCaptureResult.Audio): String? {
            if (task.cancelled) return null
            val raw = features.compute(audio) ?: return null
            return try {
                if (task.cancelled) null else evaluate(environment, session, raw, tokens, task)
            } finally { raw.fill(0f) }
        }

        override fun close() {
            try { session.close() } finally { options.close() }
        }
    }

    private fun evaluate(environment: OrtEnvironment, session: OrtSession, raw: FloatArray,
        tokens: List<String>, task: LocalModelExecutor.Task): String? {
        val metadata = session.metadata.customMetadata
        require(metadata["model_type"] == "sense_voice_ctc" && metadata["vocab_size"] == "$VOCABULARY" &&
            metadata["lfr_window_size"] == "$WINDOW" && metadata["lfr_window_shift"] == "$SHIFT" &&
            metadata["lang_auto"] == "0" && metadata["with_itn"] == "14")
        val rows = (raw.size / BINS - WINDOW) / SHIFT + 1
        if (raw.size % BINS != 0 || raw.size < BINS * WINDOW || rows !in 1..500) return null
        val signal = normalize(raw, rows, parameters(metadata["neg_mean"]), parameters(metadata["inv_stddev"]))
        try {
            OnnxTensor.createTensor(environment, signal, longArrayOf(1, rows.toLong(), FEATURES.toLong())).use { x ->
                vector(environment, rows).use { length ->
                    vector(environment, 0).use { language ->
                        vector(environment, 14).use { normalization ->
                            val inputs = mapOf("x" to x, "x_length" to length, "language" to language, "text_norm" to normalization)
                            return infer(environment, session, inputs, rows + 4, tokens, task)
                        }
                    }
                }
            }
        } finally { wipe(signal) }
    }

    private fun infer(environment: OrtEnvironment, session: OrtSession, inputs: Map<String, OnnxTensor>,
        rows: Int, tokens: List<String>, task: LocalModelExecutor.Task): String? {
        val output = session.outputNames.singleOrNull() ?: return null
        val shape = longArrayOf(1, rows.toLong(), VOCABULARY.toLong())
        OrtSession.RunOptions().use { options ->
            options.setLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL)
            task.registerCancellation { runCatching { options.setTerminate(true) } }.use {
                if (task.cancelled) return null
                // Pin the exact graph output. getFloatBuffer() copies up to 50 MB into the IME heap.
                return features.withScores(rows) { buffer ->
                    if (task.cancelled || buffer.capacity() != rows * VOCABULARY * Float.SIZE_BYTES) return@withScores null
                    val scores = buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
                    OnnxTensor.createTensor(environment, scores, shape).use { logits ->
                        session.run(inputs, emptySet(), mapOf(output to logits), options).use { results ->
                            if (task.cancelled || results.size() != 1 || results[0] !== logits ||
                                results.isResultOwner(0)) return@withScores null
                            decode(scores, rows, tokens, task)
                        }
                    }
                }
            }
        }
    }

    private fun normalize(raw: FloatArray, rows: Int, mean: FloatArray, scale: FloatArray): FloatBuffer {
        val out = ByteBuffer.allocateDirect(rows * FEATURES * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (row in 0 until rows) {
            val start = row * SHIFT * BINS
            for (column in 0 until FEATURES) out.put((raw[start + column] + mean[column]) * scale[column])
        }
        out.flip()
        return out
    }

    private fun decode(scores: FloatBuffer, rows: Int, tokens: List<String>, task: LocalModelExecutor.Task): String? {
        if (scores.remaining() != rows * VOCABULARY) return null
        val text = StringBuilder()
        var previous = 0
        var prefixes = 0
        for (row in 0 until rows) {
            if (task.cancelled) return null
            var token = 0
            var highest = Float.NEGATIVE_INFINITY
            for (index in 0 until VOCABULARY) {
                val score = scores.get()
                if (score > highest) { highest = score; token = index }
            }
            if (token != 0 && token != previous) {
                if (prefixes < 4) prefixes++
                else if (token > 2 && !tokens[token].startsWith("<|")) text.append(tokens[token])
            }
            previous = token
        }
        return text.toString().replace('▁', ' ').trim().takeIf { it.isNotBlank() && it.length <= 4096 }
    }

    private fun parameters(value: String?): FloatArray {
        require(value != null && value.length <= 12_000)
        return value.split(',').map { it.toFloat() }.toFloatArray().also { params ->
            require(params.size == FEATURES && params.all(Float::isFinite))
        }
    }

    private fun readTokens(file: File): List<String> {
        val tokens = ArrayList<String>(VOCABULARY)
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                val separator = line.lastIndexOf(' ')
                require(separator in 1..128 && tokens.size < VOCABULARY && line.substring(separator + 1).toInt() == tokens.size)
                tokens += line.substring(0, separator)
            }
        }
        require(tokens.size == VOCABULARY)
        return tokens
    }

    private fun vector(environment: OrtEnvironment, number: Int): OnnxTensor =
        OnnxTensor.createTensor(environment, IntBuffer.wrap(intArrayOf(number)), longArrayOf(1))

    private fun wipe(values: FloatBuffer) {
        if (values.isReadOnly) return
        values.rewind()
        while (values.hasRemaining()) values.put(0f)
    }

    private companion object {
        const val BINS = 80
        const val WINDOW = 7
        const val SHIFT = 6
        const val FEATURES = BINS * WINDOW
        const val VOCABULARY = 25_055
    }
}

internal interface PreparedDictation : AutoCloseable {
    fun transcribe(audio: DictationCaptureResult.Audio): String?
}

/** One loader per active voice reservation. It never receives PCM or an editor reference. */
internal class DictationWarmup : AutoCloseable {
    @Volatile private var pending: CompletableFuture<PreparedDictation?>? = null
    @Volatile var rejected = false
        private set

    fun start(lease: LocalModelStore.Lease, task: LocalModelExecutor.Task, models: LocalModels, selection: String) =
        load(task) {
            if (lease.needsDigest) {
                val matches = models.acquireForInference(task.modelId, task)?.use { checked ->
                    checked.release == lease.release && checked.files == lease.files
                } == true
                if (!matches || task.cancelled) return@load null
            }
            val files = lease.files
            when (lease.release.format) {
                LocalModelFormat.SENSE_VOICE_INT8 -> if (selection == SpeechModels.ONNX) {
                    SpeechReader.prepare(selection, files, task)
                } else SenseVoiceRuntime().prepare(files, task)
                LocalModelFormat.TINY_ASR, LocalModelFormat.VOX_MNN -> SpeechReader.prepare(selection, files, task)
                LocalModelFormat.SHERPA_NCNN -> NcnnDictation.prepare(files, task)
                LocalModelFormat.GGUF_Q4_K_M -> error("Invalid dictation model")
            }
        }

    fun load(task: LocalModelExecutor.Task, prepare: () -> PreparedDictation?) {
        check(pending == null)
        pending = CompletableFuture.supplyAsync({
            if (task.cancelled) null else prepare()
        }) { work ->
            Thread(work, "zeroinput-speech-load").start()
        }.whenComplete { reader, _ ->
            // A null native handle and an exceptional load both make further recording pointless.
            rejected = reader == null && !task.cancelled
        }
    }

    val loading get() = pending?.isDone == false

    fun awaitReady() = pending?.join()

    override fun close() {
        // Native creation cannot be interrupted. Retain the lease and reservation through cleanup,
        // including cancellation, silence and recorder errors. Only the model worker waits here.
        pending?.handle { prepared, _ -> prepared }?.join()?.close()
        pending = null
    }
}
