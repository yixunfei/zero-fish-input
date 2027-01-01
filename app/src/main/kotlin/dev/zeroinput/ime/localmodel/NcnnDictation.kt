package dev.zeroinput.ime.localmodel

import android.os.ParcelFileDescriptor
import java.io.File

/** Only the loader opens a reader. The model worker takes exclusive ownership after the join. */
internal class NcnnDictation private constructor(private val task: LocalModelExecutor.Task) : PreparedDictation {
    private var handle = 0L

    companion object {
        init { System.loadLibrary("zeroinput_speech") }

        fun prepare(files: List<File>, task: LocalModelExecutor.Task): NcnnDictation? {
            require(files.map { it.name } == NcnnModels.names)
            val reader = NcnnDictation(task)
            // Native errors must never expose an application path.
            val descriptors = ArrayList<ParcelFileDescriptor>(files.size)
            try {
                for (file in files) {
                    if (task.cancelled) return null
                    descriptors += ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                if (task.cancelled) return null
                reader.handle = reader.nativeOpen(IntArray(descriptors.size) { descriptors[it].fd })
                return reader.takeIf { it.handle != 0L }
            } finally {
                descriptors.forEach { try { it.close() } catch (_: java.io.IOException) { /* Already closed. */ } }
            }
        }
    }

    override fun transcribe(audio: DictationCaptureResult.Audio): String? {
        require(audio.sampleCount in 1..minOf(audio.samples.size, DICTATION_SAMPLE_RATE * 30))
        if (handle == 0L || task.cancelled) return null
        var remainingSteps = 1024
        for (offset in 0 until audio.sampleCount step 1600) {
            val length = minOf(1600, audio.sampleCount - offset)
            if (task.cancelled || !nativeFeed(handle, audio.samples, offset, length)) return null
            var finish = offset + length == audio.sampleCount
            while (!task.cancelled) {
                if (--remainingSteps < 0) return null
                when (nativeStep(handle, finish)) {
                    0 -> break
                    1 -> finish = false
                    else -> return null
                }
            }
        }
        if (task.cancelled) return null
        val bytes = nativeText(handle) ?: return null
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

    private external fun nativeOpen(files: IntArray): Long
    private external fun nativeFeed(handle: Long, pcm: ShortArray, offset: Int, count: Int): Boolean
    private external fun nativeStep(handle: Long, finish: Boolean): Int
    private external fun nativeText(handle: Long): ByteArray?
    private external fun nativeClose(handle: Long)
}
