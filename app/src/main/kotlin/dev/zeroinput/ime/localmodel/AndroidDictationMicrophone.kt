package dev.zeroinput.ime.localmodel

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build

/** The local dictation recorder is separate from device-agent attachment capture. */
internal class AndroidDictationMicrophone private constructor(private val record: AudioRecord) : DictationMicrophone {
    override fun start() {
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
    }

    override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING ||
            Build.VERSION.SDK_INT >= 29 && record.activeRecordingConfiguration?.isClientSilenced == true) {
            return AudioRecord.ERROR_INVALID_OPERATION
        }
        return record.read(samples, offset, maximum, AudioRecord.READ_NON_BLOCKING)
    }

    override fun close() {
        try {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
        } finally { record.release() }
    }

    companion object {
        fun open(context: Context): AndroidDictationMicrophone? {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
            val minimum = AudioRecord.getMinBufferSize(DICTATION_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum !in 1..MAX_PLATFORM_BUFFER) return null
            val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, DICTATION_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, STARTUP_BUFFER_BYTES))
            if (record.state == AudioRecord.STATE_INITIALIZED) return AndroidDictationMicrophone(record)
            record.release()
            return null
        }

        // Keep the first second while the IME rechecks the editor after startRecording().
        // Capacity does not delay reads. The worker still polls non-blocking 20 ms frames.
        internal const val STARTUP_BUFFER_BYTES = DICTATION_SAMPLE_RATE * Short.SIZE_BYTES
        private const val MAX_PLATFORM_BUFFER = 64 * 1024
    }
}
