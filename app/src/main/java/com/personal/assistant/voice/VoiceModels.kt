package com.personal.assistant.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * The on-phone voice models (sherpa-onnx), loaded from app/src/main/assets.
 * - Wake word: an open-vocabulary keyword spotter; the phrase is in assets/kws/keywords.txt.
 * - Voice lock: a speaker-recognition model that turns speech into a "voiceprint".
 * - Speech detection: Silero VAD, to know when you've finished talking.
 */
object VoiceModels {

    fun keywordSpotter(context: Context): KeywordSpotter {
        val config = KeywordSpotterConfig().apply {
            modelConfig.transducer.encoder = "kws/encoder.onnx"
            modelConfig.transducer.decoder = "kws/decoder.onnx"
            modelConfig.transducer.joiner = "kws/joiner.onnx"
            modelConfig.tokens = "kws/tokens.txt"
            modelConfig.modelType = "zipformer2"
            modelConfig.numThreads = 1
            keywordsFile = "kws/keywords.txt"
            // Higher score/lower threshold = triggers more easily (and falsely more often).
            keywordsScore = 1.5f
            keywordsThreshold = 0.20f
            maxActivePaths = 4
            numTrailingBlanks = 1
        }
        return KeywordSpotter(context.assets, config)
    }

    fun vad(context: Context): Vad {
        val config = VadModelConfig().apply {
            sileroVadModelConfig.model = "vad/silero_vad.onnx"
            sileroVadModelConfig.threshold = 0.5f
            sileroVadModelConfig.minSilenceDuration = 0.25f
            sileroVadModelConfig.minSpeechDuration = 0.2f
            sileroVadModelConfig.windowSize = 512
            sampleRate = SAMPLE_RATE
            numThreads = 1
        }
        return Vad(context.assets, config)
    }

    fun speakerExtractor(context: Context): SpeakerEmbeddingExtractor =
        SpeakerEmbeddingExtractor(
            context.assets,
            SpeakerEmbeddingExtractorConfig(model = "speaker/speaker.onnx", numThreads = 2, debug = false, provider = "cpu"),
        )
}

/** Turns audio into a voiceprint (a list of numbers describing the voice). */
fun SpeakerEmbeddingExtractor.voiceprint(samples: FloatArray): FloatArray? {
    val stream = createStream()
    try {
        stream.acceptWaveform(samples, SAMPLE_RATE)
        stream.inputFinished()
        return if (isReady(stream)) compute(stream) else null
    } finally {
        stream.release()
    }
}
