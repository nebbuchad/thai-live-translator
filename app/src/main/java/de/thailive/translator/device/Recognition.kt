package de.thailive.translator.device

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKitException
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import de.thailive.translator.core.MissingPackException
import de.thailive.translator.core.SpeechModel
import de.thailive.translator.core.TextTranslator
import de.thailive.translator.core.ThaiRecognizer
import de.thailive.translator.core.Transcriber
import de.thailive.translator.core.Transcript
import de.thailive.translator.core.UtteranceSegmenter
import de.thailive.translator.core.WindowContext
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

internal val modelThreads: Int get() = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

/** Whisper through sherpa-onnx, completely on the phone. */
class WhisperTranscriber private constructor(val model: SpeechModel, private val recognizer: OfflineRecognizer) : Transcriber {

    @Synchronized
    override fun transcribe(samples: FloatArray, candidates: List<String>, language: String?): Transcript {
        val stream = recognizer.createStream()
        try {
            if (language != null) stream.setOption("language", language)
            else if (candidates.isNotEmpty()) stream.setOption("language_candidates", candidates.joinToString(","))
            // The library default of 6 tokens per second cuts Thai off in the middle:
            // Thai needs about 0.8 tokens per letter in Whisper.
            stream.setOption("max_tokens_per_second", "20")
            stream.setOption("max_context_tokens", "-1")
            stream.acceptWaveform(samples, UtteranceSegmenter.SAMPLE_RATE)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            return Transcript(result.text, language ?: result.lang.trim('<', '|', '>'))
        } finally {
            stream.release()
        }
    }

    @Synchronized
    private fun release() = recognizer.release()

    companion object {
        private var loaded: WhisperTranscriber? = null

        /** Takes several seconds the first time. Only one model is kept in memory. */
        @Synchronized
        fun load(context: Context, model: SpeechModel): WhisperTranscriber {
            loaded?.let { if (it.model == model) return it else it.release() }
            loaded = null
            val dir = speechModelDir(context, model)
            fun path(name: String): String = File(dir, name).absolutePath
            val config = OfflineRecognizerConfig(
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = path(model.encoder),
                        decoder = path(model.decoder),
                        language = "", // detect
                        task = "transcribe",
                    ),
                    tokens = path(model.tokens),
                    modelType = "whisper",
                    numThreads = modelThreads,
                ),
            )
            return WhisperTranscriber(model, OfflineRecognizer(config = config)).also { loaded = it }
        }
    }
}

/** The Thai Zipformer model that is packed into the app. */
class ThaiZipformer private constructor(private val recognizer: OfflineRecognizer) : ThaiRecognizer {
    @Synchronized
    override fun recognize(samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, UtteranceSegmenter.SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    companion object {
        private const val DIR = "thai"
        private var loaded: ThaiZipformer? = null

        /** Null if this build does not contain the model. */
        @Synchronized
        fun load(context: Context): ThaiZipformer? {
            loaded?.let { return it }
            if (context.assets.list(DIR)?.contains("tokens.txt") != true) return null
            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = UtteranceSegmenter.SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = "$DIR/encoder.onnx",
                        decoder = "$DIR/decoder.onnx",
                        joiner = "$DIR/joiner.onnx",
                    ),
                    tokens = "$DIR/tokens.txt",
                    modelType = "transducer",
                    numThreads = modelThreads,
                ),
            )
            return ThaiZipformer(OfflineRecognizer(context.assets, config)).also { loaded = it }
        }
    }
}

/** Speech probability for one window of audio. Use from one thread. */
class SpeechDetector(context: Context) {
    private val vad = Vad(
        assetManager = context.assets,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(model = "silero_vad.onnx", windowSize = UtteranceSegmenter.WINDOW),
            sampleRate = UtteranceSegmenter.SAMPLE_RATE,
        ),
    )

    private val context = WindowContext()

    // compute() of the library passes the samples to the model as they are. The
    // model hears speech only if the end of the previous window comes first.
    fun probability(window: FloatArray): Float = vad.compute(context.extend(window))
    fun reset() { vad.reset(); context.reset() }
    fun release() = vad.release()
}

/** The fast baseline. */
class MlKitTranslator : TextTranslator {
    private var client: Translator? = null
    private var direction: Pair<String, String>? = null
    private val manager = RemoteModelManager.getInstance()

    @Synchronized
    override fun translate(text: String, from: String, to: String): String {
        for (language in listOf(from, to)) {
            val model = TranslateRemoteModel.Builder(language).build()
            if (!Tasks.await(manager.isModelDownloaded(model), 20, TimeUnit.SECONDS)) throw MissingPackException(language)
        }
        if (direction != from to to) {
            client?.close()
            client = Translation.getClient(
                TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build(),
            )
            direction = from to to
        }
        try {
            return Tasks.await(client!!.translate(text), 60, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is MlKitException && cause.errorCode == MlKitException.NOT_FOUND) throw MissingPackException(from)
            throw cause as? Exception ?: e
        }
    }
}

/** Loads the better translation model once; null if it is missing or does not load. */
object BetterTranslation {
    private var loaded: LlamaModel? = null

    @Synchronized
    fun load(context: Context): LlamaModel? {
        loaded?.let { return it }
        val file = betterModelFile(context)
        if (!LlamaModel.available || !file.exists()) return null
        return try {
            LlamaModel(file.absolutePath, modelThreads).also { loaded = it }
        } catch (e: IllegalStateException) {
            null
        }
    }
}
