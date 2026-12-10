package com.personal.assistant.voice

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Wake word learned from the owner's own recordings of it ("Gang").
 *
 * The stock keyword model barely hears a short word in an Indian accent on a quiet mic, so this
 * matches live sound against the owner's examples instead: MFCC features + subsequence DTW.
 * Same phone, same mic, same speaker: that's what makes simple template matching work well here.
 * The Python copy used to tune it lives in tools/wake_tune.py; keep the two in step.
 */
class PersonalWake(context: Context) {
    private val dir = File(context.filesDir, "wake")
    private val file = File(dir, "templates.bin")
    // v2: the old learned.bin also picked up words from ordinary conversation, so it is dropped.
    private val learnedFile = File(dir, "learned_v2.bin")
    private val negativesFile = File(dir, "negatives.bin")
    private val learnedNegFile = File(dir, "learned_neg.bin")

    @Volatile var templates: List<Array<FloatArray>> = emptyList(); private set
    /** "Gang"s heard in real use that led to a command: added over time, newest last. */
    @Volatile var learned: List<Array<FloatArray>> = emptyList(); private set
    /** Bits of the owner's ordinary speech (taught in setup): a live sound closer to these than to "Gang" is ignored. */
    @Volatile var negatives: List<Array<FloatArray>> = emptyList(); private set
    /** Sounds that woke it by mistake (the transcript showed no "Gang"), added over time. */
    @Volatile var learnedNeg: List<Array<FloatArray>> = emptyList(); private set
    /** A match must score below this (0 = identical, 1 = unrelated). */
    @Volatile var threshold = 0f; private set

    val isSetUp get() = templates.size >= 3

    init { load() }

    fun save(newTemplates: List<Array<FloatArray>>, newThreshold: Float, newNegatives: List<Array<FloatArray>>) {
        dir.mkdirs()
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeFloat(newThreshold)
            writeList(out, newTemplates)
        }
        DataOutputStream(negativesFile.outputStream().buffered()).use { out -> writeList(out, newNegatives) }
        templates = newTemplates; threshold = newThreshold; negatives = newNegatives
        learnedFile.delete(); learned = emptyList()
        learnedNegFile.delete(); learnedNeg = emptyList()
    }

    /** Forgets everything learned (when the wake word changes). */
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
        templates = emptyList(); learned = emptyList(); negatives = emptyList(); learnedNeg = emptyList(); threshold = 0f
    }

    /** Adds a real-use "Gang" (cut from [audio]); returns false if no clean word was found in it. */
    fun learn(audio: FloatArray): Boolean {
        // The detector fires right as the word ends, so the word is at the end of [audio]. Cut a window the
        // size of the taught word from there: in running speech ("Hey Jude, open...") the whole clip is
        // speech, and trimming all of it found no single word, so nothing was ever learned.
        val longest = templates.maxOfOrNull { it.size } ?: 80
        val tail = audio.copyOfRange(max(0, audio.size - (longest * 13 / 10 + 15) * Mfcc.HOP), audio.size)
        val word = trimToWord(tail) ?: tail.takeIf { it.size >= 12 * Mfcc.HOP } ?: return false
        learned = (learned + listOf(templateOf(word))).takeLast(MAX_LEARNED)
        dir.mkdirs()
        DataOutputStream(learnedFile.outputStream().buffered()).use { out -> writeList(out, learned) }
        saveWav("learned_${System.currentTimeMillis() % 100000}.wav", word)
        return true
    }

    /** Remembers a sound that woke it by mistake, so it won't wake for it again. */
    fun learnMistake(audio: FloatArray): Boolean {
        val word = trimToWord(audio) ?: return false
        learnedNeg = (learnedNeg + listOf(templateOf(word))).takeLast(MAX_LEARNED_NEG)
        dir.mkdirs()
        DataOutputStream(learnedNegFile.outputStream().buffered()).use { out -> writeList(out, learnedNeg) }
        saveWav("mistake_${System.currentTimeMillis() % 100000}.wav", word)
        return true
    }

    private fun writeList(out: DataOutputStream, list: List<Array<FloatArray>>) {
        out.writeInt(list.size)
        list.forEach { t ->
            out.writeInt(t.size); out.writeInt(t[0].size)
            t.forEach { f -> f.forEach(out::writeFloat) }
        }
    }

    private fun readList(input: DataInputStream): List<Array<FloatArray>> = List(input.readInt()) {
        val m = input.readInt(); val d = input.readInt()
        Array(m) { FloatArray(d) { input.readFloat() } }
    }

    fun saveWav(name: String, audio: FloatArray) {
        dir.mkdirs()
        File(dir, name).writeBytes(Audio.wav(audio))
    }

    private fun load() {
        runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val thr = input.readFloat()
                templates = readList(input)
                threshold = thr
            }
        }
        runCatching { DataInputStream(learnedFile.inputStream().buffered()).use { learned = readList(it) } }
        runCatching { DataInputStream(negativesFile.inputStream().buffered()).use { negatives = readList(it) } }
        runCatching { DataInputStream(learnedNegFile.inputStream().buffered()).use { learnedNeg = readList(it) } }
        File(dir, "learned.bin").delete()
    }

    companion object {
        private const val MAX_LEARNED = 12
        private const val MAX_LEARNED_NEG = 40
        private const val MAX_NEGATIVES = 120
        /**
         * Never stricter than this. Real-use "Gang"s (phone on the table, mid-sentence) score
         * ~0.11-0.25 against setup recordings, so the setup-only threshold was missing half of them.
         */
        const val MIN_THRESHOLD = 0.165f
        const val MAX_THRESHOLD = 0.2f
        /** Cuts the spoken word out of a short recording; null if there's no clear word in it. */
        fun trimToWord(clip: FloatArray): FloatArray? {
            val feats = Mfcc.compute(clip)
            if (feats.energy.size < 10) return null
            val sorted = feats.energy.sorted()
            val floor = sorted[sorted.size / 10]
            val peak = sorted.last()
            if (peak - floor < 12f) return null
            val gate = max(floor + 10f, peak - 30f)
            val first = feats.energy.indexOfFirst { it > gate }
            val last = feats.energy.indexOfLast { it > gate }
            val frames = last - first + 1
            if (frames < 12 || frames > 110) return null
            val start = max(0, (first - 4) * Mfcc.HOP)
            val end = min(clip.size, (last + 4) * Mfcc.HOP + Mfcc.WIN)
            return clip.copyOfRange(start, end)
        }

        fun templateOf(word: FloatArray): Array<FloatArray> = Mfcc.compute(word).coeffs

        /**
         * Picks the threshold from the setup recordings: [words] are the owner's "Gang"s, [other] is
         * them saying other, similar words. Returns (threshold, debug summary).
         */
        fun calibrate(words: List<FloatArray>, others: List<FloatArray>): Pair<Float, String> {
            val temps = words.map(::templateOf)
            // How well each "Gang" matches the others (leave-one-out).
            val pos = words.indices.map { k ->
                val det = Detector(temps.filterIndexed { i, _ -> i != k }, threshold = -1f)
                det.minScoreOver(padded(words[k]))
            }.sorted()
            val neg = others.minOf { Detector(temps, threshold = -1f).minScoreOver(it) }
            val posHigh = pos[(pos.size * 3) / 4]
            val thr = if (neg > posHigh) posHigh + 0.55f * (neg - posHigh) else (pos[pos.size / 2] + neg) / 2
            val summary = "pos=%s neg=%.3f thr=%.3f".format(pos.joinToString { "%.3f".format(it) }, neg, thr)
            return thr to summary
        }

        /**
         * Cuts word-sized pieces out of the owner talking normally ([speech]), to compare live sound
         * against: "is this more like Gang, or more like how I usually talk?". Pieces that sound like
         * "Gang" itself are left out.
         */
        fun negativesFrom(speech: List<FloatArray>, words: List<FloatArray>): List<Array<FloatArray>> {
            val temps = words.map(::templateOf)
            val len = temps.map { it.size }.sorted()[temps.size / 2]
            val hop = maxOf(4, len / 3)
            val out = ArrayList<Array<FloatArray>>()
            for (audio in speech) {
                val f = Mfcc.compute(audio)
                if (f.energy.size < len) continue
                val sorted = f.energy.sorted()
                val gate = sorted[sorted.size / 10] + 10f
                var s = 0
                while (s + len <= f.energy.size) {
                    var loud = 0
                    for (i in s until s + len) if (f.energy[i] > gate) loud++
                    if (loud >= len * 6 / 10) {
                        val piece = f.coeffs.copyOfRange(s, s + len)
                        val likeGang = temps.minOf { dtwBest(it, piece.toList(), piece.size - 1) }
                        if (likeGang > 0.12f) out += piece
                    }
                    s += hop
                }
            }
            // Keep an even spread if there are too many.
            return if (out.size <= MAX_NEGATIVES) out else List(MAX_NEGATIVES) { out[it * out.size / MAX_NEGATIVES] }
        }

        private fun padded(a: FloatArray): FloatArray {
            val pad = FloatArray(SAMPLE_RATE / 4)
            return pad + a + pad
        }
    }

    /** The threshold actually used: the calibrated one, kept within sensible bounds. */
    val effectiveThreshold get() = threshold.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)

    /**
     * Matches up to here count as "maybe": they're checked quietly (no beep, no pop-up) and only wake
     * the assistant if the speech check confirms the wake word. Real-use scores run higher than setup ones.
     */
    val looseThreshold get() = (effectiveThreshold + 0.07f).coerceAtMost(0.27f)

    fun detector(): Detector? =
        if (isSetUp) Detector(templates + learned, looseThreshold, negatives + learnedNeg) else null

    /**
     * Streaming matcher: feed it mic audio; it says when the wake word was just spoken.
     * A sound that matches "Gang" but matches the owner's ordinary speech ([negs]) even better is ignored.
     */
    class Detector(
        @Volatile var temps: List<Array<FloatArray>>,
        private val threshold: Float,
        @Volatile var negs: List<Array<FloatArray>> = emptyList(),
    ) {
        private val mfcc = Mfcc.Stream()
        private val maxFrames = (temps.maxOfOrNull { it.size } ?: 50) * 2 + 10
        private val buf = ArrayDeque<FloatArray>()
        private val energy = ArrayDeque<Float>()
        private var noise = -60f
        private var newFrames = 0
        /** Best (lowest) score in the current stretch of speech, for the diagnostics log. */
        var burstBest = 1f; private set
        private var quietFrames = 0
        var onBurstEnd: ((Float) -> Unit)? = null
        /** Called when a match was thrown out because it sounded more like ordinary speech: (gang score, speech score). */
        var onRejected: ((Float, Float) -> Unit)? = null

        fun reset() { buf.clear(); energy.clear(); newFrames = 0; burstBest = 1f }

        /** Returns the match score if the wake word was just heard, else null. */
        fun accept(samples: FloatArray): Float? {
            var hit: Float? = null
            mfcc.accept(samples) { c, e ->
                buf.addLast(c); energy.addLast(e)
                if (buf.size > maxFrames) { buf.removeFirst(); energy.removeFirst() }
                // Slow-moving noise floor.
                noise = if (e < noise) 0.9f * noise + 0.1f * e else noise + 0.01f
                newFrames++
                if (e > noise + 10f) quietFrames = 0 else if (++quietFrames == 30 && burstBest < 1f) {
                    onBurstEnd?.invoke(burstBest); burstBest = 1f
                }
            }
            if (newFrames >= 5 && buf.size >= 12) {
                val score = scoreRecent(newFrames)
                newFrames = 0
                if (score != null) {
                    burstBest = min(burstBest, score)
                    if (score < threshold) {
                        val neg = negativeScore()
                        if (neg != null && neg < score * 0.92f) {
                            onRejected?.invoke(score, neg)
                            reset()
                        } else {
                            hit = score; reset()
                        }
                    }
                }
            }
            return hit
        }

        /** Lowest score anywhere in [audio] (used for calibration). */
        fun minScoreOver(audio: FloatArray): Float {
            var best = 1f
            var i = 0
            while (i < audio.size) {
                val end = min(audio.size, i + 1600)
                accept(audio.copyOfRange(i, end))
                best = min(best, burstBest)
                i = end
            }
            return min(best, burstBest)
        }

        private var lastFirstEnd = 0

        /** How well the same stretch matches ordinary speech (mean of the best 2); null if there are none. */
        private fun negativeScore(): Float? {
            val ns = negs
            if (ns.isEmpty()) return null
            val x = buf.toList()
            val scores = FloatArray(ns.size) { dtwBest(ns[it], x, lastFirstEnd) }
            scores.sort()
            return if (scores.size >= 2) (scores[0] + scores[1]) / 2 else scores[0]
        }

        /** Score for a word ending at one of the last [recent] frames; null if it was too quiet. */
        private fun scoreRecent(recent: Int): Float? {
            val x = buf.toList()
            val n = x.size
            val en = energy.toList()
            val firstEnd = max(0, n - recent)
            lastFirstEnd = firstEnd
            // Some frame near the end must be clearly louder than the background.
            var loud = -200f
            for (j in max(0, n - 60) until n) loud = max(loud, en[j])
            if (loud < noise + 10f) return null
            val ts = temps
            val perTemplate = FloatArray(ts.size) { t -> dtwBest(ts[t], x, firstEnd) }
            perTemplate.sort()
            return if (perTemplate.size >= 2) (perTemplate[0] + perTemplate[1]) / 2 else perTemplate[0]
        }
    }
}

/**
 * Subsequence DTW: best cost of matching all of [t] against a stretch of [x] that ends at or after
 * [firstEnd], normalised per template frame. Steps allow the live word to be half to twice as long.
 */
internal fun dtwBest(t: Array<FloatArray>, x: List<FloatArray>, firstEnd: Int): Float {
    val m = t.size; val n = x.size
    val inf = Float.MAX_VALUE / 4
    val d = Array(m) { i -> FloatArray(n) { j -> cosDist(t[i], x[j]) } }
    val acc = Array(m) { FloatArray(n) { inf } }
    for (j in 0 until n) acc[0][j] = d[0][j]
    for (i in 1 until m) for (j in 1 until n) {
        var best = acc[i - 1][j - 1]
        if (j >= 2) best = min(best, acc[i - 1][j - 2])
        if (i >= 2) best = min(best, acc[i - 2][j - 1] + d[i - 1][j])
        acc[i][j] = d[i][j] + best
    }
    var out = inf
    for (j in firstEnd until n) out = min(out, acc[m - 1][j])
    return out / m
}

private fun cosDist(a: FloatArray, b: FloatArray): Float {
    var dot = 0f; var na = 0f; var nb = 0f
    for (k in a.indices) { dot += a[k] * b[k]; na += a[k] * a[k]; nb += b[k] * b[k] }
    return if (na == 0f || nb == 0f) 1f else 1f - dot / sqrt(na * nb)
}

/** MFCC features: 25 ms frames every 10 ms, 26 mel bands, coefficients 1..12. */
object Mfcc {
    const val WIN = 400
    const val HOP = 160
    private const val NFFT = 512
    private const val MELS = 26
    private const val COEFFS = 12

    class Features(val coeffs: Array<FloatArray>, val energy: FloatArray)

    fun compute(audio: FloatArray): Features {
        val c = ArrayList<FloatArray>(); val e = ArrayList<Float>()
        Stream().accept(audio) { cc, ee -> c += cc; e += ee }
        return Features(c.toTypedArray(), e.toFloatArray())
    }

    private val window = FloatArray(WIN) { (0.54 - 0.46 * cos(2 * PI * it / (WIN - 1))).toFloat() }
    private val melBank: Array<FloatArray> = run {
        fun mel(f: Double) = 2595 * log10(1 + f / 700)
        fun hz(m: Double) = 700 * (Math.pow(10.0, m / 2595) - 1)
        val lo = mel(60.0); val hi = mel(7000.0)
        val pts = DoubleArray(MELS + 2) { hz(lo + (hi - lo) * it / (MELS + 1)) * NFFT / SAMPLE_RATE }
        Array(MELS) { m ->
            FloatArray(NFFT / 2 + 1) { k ->
                val l = pts[m]; val c = pts[m + 1]; val r = pts[m + 2]
                when {
                    k <= l || k >= r -> 0f
                    k <= c -> ((k - l) / (c - l)).toFloat()
                    else -> ((r - k) / (r - c)).toFloat()
                }
            }
        }
    }
    private val dct = Array(COEFFS) { i ->
        FloatArray(MELS) { m -> cos(PI * (i + 1) * (m + 0.5) / MELS).toFloat() }
    }

    /** Turns a continuous stream of samples into frames. */
    class Stream {
        private val pending = FloatArray(WIN)
        private var filled = 0
        private var prev = 0f

        fun accept(samples: FloatArray, onFrame: (FloatArray, Float) -> Unit) {
            for (s in samples) {
                val emph = s - 0.97f * prev; prev = s
                pending[filled++] = emph
                if (filled == WIN) {
                    onFrame(frame(pending), energyDb(pending))
                    System.arraycopy(pending, HOP, pending, 0, WIN - HOP)
                    filled = WIN - HOP
                }
            }
        }
    }

    private fun energyDb(f: FloatArray): Float {
        var s = 0.0
        for (v in f) s += v * v
        return (10 * log10(s / f.size + 1e-10)).toFloat()
    }

    private fun frame(f: FloatArray): FloatArray {
        val re = FloatArray(NFFT); val im = FloatArray(NFFT)
        for (i in 0 until WIN) re[i] = f[i] * window[i]
        fft(re, im)
        val power = FloatArray(NFFT / 2 + 1) { re[it] * re[it] + im[it] * im[it] }
        val logMel = FloatArray(MELS) { m ->
            var s = 0f
            val bank = melBank[m]
            for (k in power.indices) s += bank[k] * power[k]
            ln(s + 1e-8f)
        }
        return FloatArray(COEFFS) { i ->
            var s = 0f
            for (m in 0 until MELS) s += dct[i][m] * logMel[m]
            s
        }
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = re[b] * cr - im[b] * ci
                    val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
