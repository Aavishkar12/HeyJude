package com.personal.assistant.voice

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.sqrt

/**
 * The owner's saved voiceprints (from the "Record my voice" setup), stored only on the phone.
 * A new recording is compared against them; the best similarity (0..1) decides if it's you.
 */
class VoiceProfile(context: Context) {
    private val file = File(context.filesDir, "voice_profile.bin")

    @Volatile
    var prints: List<FloatArray> = load()
        private set

    val isSetUp get() = prints.isNotEmpty()

    fun save(newPrints: List<FloatArray>) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(newPrints.size)
            newPrints.forEach { p -> out.writeInt(p.size); p.forEach(out::writeFloat) }
        }
        prints = newPrints
    }

    fun clear() {
        file.delete()
        prints = emptyList()
    }

    /** How much [print] sounds like the owner: about 0.6+ is usually the same person. */
    fun similarity(print: FloatArray): Float = prints.maxOfOrNull { cosine(it, print) } ?: 0f

    private fun load(): List<FloatArray> = runCatching {
        DataInputStream(file.inputStream().buffered()).use { input ->
            List(input.readInt()) { FloatArray(input.readInt()) { input.readFloat() } }
        }
    }.getOrDefault(emptyList())

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return if (na == 0f || nb == 0f) 0f else dot / (sqrt(na) * sqrt(nb))
    }
}
