package app.traduttore.simultaneo

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

const val SAMPLE_RATE = 16000

/** Una frase parlata: posizione di inizio (in campioni) e audio. */
class Segment(val start: Long, val samples: FloatArray)

/** Taglia un flusso audio continuo in frasi, usando le pause di chi parla. */
class Segmenter(context: Context, minSilence: Float, maxSpeech: Float) {
    private val vad = Vad(
        context.assets,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "silero_vad.onnx",
                minSilenceDuration = minSilence,
                maxSpeechDuration = maxSpeech,
            ),
            sampleRate = SAMPLE_RATE,
        ),
    )

    fun feed(samples: FloatArray): List<Segment> {
        vad.acceptWaveform(samples)
        return drain()
    }

    fun finish(): List<Segment> {
        vad.flush()
        return drain()
    }

    private fun drain() = buildList {
        while (!vad.empty()) {
            vad.front().let { add(Segment(it.start, it.samples)) }
            vad.pop()
        }
    }

    val speaking get() = vad.isSpeechDetected()
    fun release() = vad.release()
}

/** Trasforma la voce in testo, direttamente sul telefono. */
object Speech {
    private var recognizer: OfflineRecognizer? = null
    private var key = ""

    /** Carica il modello in memoria: alcuni secondi la prima volta, poi è immediato. */
    @Synchronized
    fun load(context: Context, direction: Direction): OfflineRecognizer {
        val model = Prefs(context).speechModel
        val store = ModelStore(context)
        check(store.isReady(model)) {
            "Prima scarica il riconoscimento vocale: Impostazioni, punto 1."
        }
        // Parakeet riconosce la lingua da solo; Whisper va caricato per la lingua scelta.
        val wanted = if (model == SpeechModel.LIGHT) "$model-${direction.from.language}" else "$model"
        recognizer?.let { if (key == wanted) return it }
        release()

        fun path(name: String) = store.file(model, name).absolutePath
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        val config = when (model) {
            SpeechModel.ACCURATE -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = path("encoder.int8.onnx"),
                    decoder = path("decoder.int8.onnx"),
                    joiner = path("joiner.int8.onnx"),
                ),
                tokens = path("tokens.txt"),
                modelType = "nemo_transducer",
                numThreads = threads,
            )
            SpeechModel.LIGHT -> OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = path("base-encoder.int8.onnx"),
                    decoder = path("base-decoder.int8.onnx"),
                    language = direction.from.language,
                ),
                tokens = path("base-tokens.txt"),
                modelType = "whisper",
                numThreads = threads,
            )
        }
        return OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = config)).also {
            recognizer = it
            key = wanted
        }
    }

    @Synchronized
    fun transcribe(context: Context, samples: FloatArray, direction: Direction): String {
        val r = load(context, direction)
        val stream = r.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            r.decode(stream)
            return r.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    @Synchronized
    fun release() {
        recognizer?.release()
        recognizer = null
        key = ""
    }
}
