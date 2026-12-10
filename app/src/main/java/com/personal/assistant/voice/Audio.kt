package com.personal.assistant.voice

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val SAMPLE_RATE = 16_000

object Audio {
    fun toFloats(pcm: ShortArray, count: Int): FloatArray = FloatArray(count) { pcm[it] / 32768f }

    /**
     * Turns quiet recordings up so the loudest part sits near 70% (at most 15x louder).
     * This phone's mic is soft; without this, Gemini sometimes hears "nothing" in a real request.
     */
    fun louder(samples: FloatArray): FloatArray {
        // The 99.9th-percentile level, so one click doesn't decide the gain.
        val sorted = samples.map { kotlin.math.abs(it) }.sorted()
        val peak = sorted.getOrNull((sorted.size * 0.999).toInt().coerceAtMost(sorted.size - 1)) ?: return samples
        if (peak <= 0f) return samples
        val gain = (0.7f / peak).coerceIn(1f, 15f)
        return FloatArray(samples.size) { (samples[it] * gain).coerceIn(-1f, 1f) }
    }

    /** 16-bit mono WAV file bytes, for sending audio to Gemini. */
    fun wav(samples: FloatArray): ByteArray {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { data.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.capacity()); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(SAMPLE_RATE); putInt(SAMPLE_RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.capacity())
        }
        return ByteArrayOutputStream().apply { write(header.array()); write(data.array()) }.toByteArray()
    }
}

/** Keeps the last [capacity] samples of microphone audio. */
class RingBuffer(private val capacity: Int) {
    private val data = FloatArray(capacity)
    private var end = 0
    private var size = 0

    fun add(samples: FloatArray) {
        for (s in samples) {
            data[end] = s
            end = (end + 1) % capacity
            if (size < capacity) size++
        }
    }

    /** The most recent [count] samples, oldest first. */
    fun last(count: Int): FloatArray {
        val n = minOf(count, size)
        return FloatArray(n) { data[(end - n + it + capacity) % capacity] }
    }
}
