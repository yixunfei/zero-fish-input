package dev.zeroinput.ime.localmodel

import android.os.ParcelFileDescriptor
import java.io.File

/** A verified file lease outlives this reader, including a cancelled native call. */
internal class SpeechReader private constructor(private val task: LocalModelExecutor.Task) : PreparedDictation {
    private var handle = 0L

    companion object {
        init { System.loadLibrary("zeroinput_asr") }

        fun prepare(selection: String, files: List<File>, task: LocalModelExecutor.Task): SpeechReader? {
            val type = when (selection) {
                SpeechModels.TINY -> 1
                SpeechModels.ONNX -> 2
                SpeechModels.VOX -> 3
                else -> return null
            }
            val release = LocalModelCatalog.speechModel(selection)?.release ?: return null
            if (task.modelId != release.id || files.map { it.name } != release.files.map { it.name }) return null
            val reader = SpeechReader(task)
            val descriptors = ArrayList<ParcelFileDescriptor>(files.size)
            try {
                for (file in files) {
                    if (task.cancelled) return null
                    descriptors += ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                if (task.cancelled) return null
                reader.handle = reader.nativeOpen(type, IntArray(descriptors.size) { descriptors[it].fd })
                return reader.takeIf { it.handle != 0L }
            } finally {
                descriptors.forEach { try { it.close() } catch (_: java.io.IOException) { /* Already closed. */ } }
            }
        }
    }

    @Suppress("unused") // Synchronously called by the JNI reader between inference steps.
    private fun cancelled() = task.cancelled

    override fun transcribe(audio: DictationCaptureResult.Audio): String? {
        require(audio.sampleCount in 1..minOf(audio.samples.size, DICTATION_SAMPLE_RATE * 30))
        if (handle == 0L || task.cancelled) return null
        val bytes = nativeDecode(handle, audio.samples, audio.sampleCount) ?: return null
        return try {
            bytes.decodeToString(throwOnInvalidSequence = true).trim().takeIf {
                !task.cancelled && it.isNotBlank() && it.length <= 4096 && it.none(Char::isISOControl)
            }
        } finally { bytes.fill(0) }
    }

    override fun close() {
        val current = handle
        handle = 0
        if (current != 0L) nativeClose(current)
    }

    private external fun nativeOpen(type: Int, descriptors: IntArray): Long
    private external fun nativeDecode(handle: Long, samples: ShortArray, count: Int): ByteArray?
    private external fun nativeClose(handle: Long)
}
