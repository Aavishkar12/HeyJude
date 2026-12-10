package com.personal.assistant.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

object Mic {
    /** 16 kHz mono microphone, tuned for speech. Caller must hold RECORD_AUDIO. */
    @SuppressLint("MissingPermission")
    fun open(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, SAMPLE_RATE), // at least half a second of buffer
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
        return record
    }

    /** Records for a fixed time (blocking; call off the main thread). Used for voice setup. */
    fun recordSeconds(seconds: Float, isCancelled: () -> Boolean = { false }): FloatArray {
        val record = open()
        val out = FloatArray((seconds * SAMPLE_RATE).toInt())
        val buf = ShortArray(1600)
        var filled = 0
        try {
            record.startRecording()
            while (filled < out.size && !isCancelled()) {
                val n = record.read(buf, 0, minOf(buf.size, out.size - filled))
                if (n <= 0) continue
                for (i in 0 until n) out[filled + i] = buf[i] / 32768f
                filled += n
            }
        } finally {
            record.stop()
            record.release()
        }
        return out.copyOf(filled)
    }
}
