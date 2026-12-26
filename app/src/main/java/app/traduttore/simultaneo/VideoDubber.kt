package app.traduttore.simultaneo

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList

/** Una frase tradotta e già pronta come audio, con il momento esatto in cui va letta. */
class Clip(val startMs: Long, val endMs: Long, val file: File, val durationMs: Long, val text: String)

/**
 * Prepara in anticipo la voce tradotta di un video salvato sul telefono: legge la traccia
 * audio più in fretta della riproduzione, così ogni frase è pronta prima che serva.
 */
class VideoDubber(
    private val context: Context, private val uri: Uri,
    private val voice: Voice, private val translator: Translator,
) {
    val clips = CopyOnWriteArrayList<Clip>()

    /** Fino a che punto del video la traduzione è pronta. */
    @Volatile var readyUntilMs = 0L
        private set
    @Volatile var finished = false
        private set

    suspend fun run() = withContext(Dispatchers.Default) {
        val direction = Prefs(context).direction
        Speech.load(context, direction)
        voice.prepare(direction)
        val segmenter = Segmenter(context, minSilence = 0.4f, maxSpeech = 10f)
        try {
            var fed = 0L
            var offsetMs = -1L
            decode { samples, ptsMs ->
                ensureActive()
                if (offsetMs < 0) offsetMs = ptsMs
                fed += samples.size
                val segments = segmenter.feed(samples)
                segments.forEach { process(it, offsetMs, direction) }
                // Se nessuno sta parlando, tutto ciò che è stato letto finora è pronto.
                if (!segmenter.speaking) {
                    readyUntilMs = maxOf(readyUntilMs, offsetMs + fed * 1000 / SAMPLE_RATE - 1_000)
                }
            }
            segmenter.finish().forEach { process(it, maxOf(offsetMs, 0), direction) }
            finished = true
        } finally {
            segmenter.release()
        }
    }

    private suspend fun process(s: Segment, offsetMs: Long, direction: Direction) {
        val start = offsetMs + s.start * 1000 / SAMPLE_RATE
        val end = start + s.samples.size * 1000L / SAMPLE_RATE
        val text = Speech.transcribe(context, s.samples, direction)
        if (text.any { it.isLetterOrDigit() }) {
            val translated = translator.translate(text, direction).text
            val file = voice.synthesize(translated, direction)
            Log.d("Traduttore", "pronta la frase a $start ms")
            clips.add(Clip(start, end, file, duration(file), translated))
        }
        readyUntilMs = maxOf(readyUntilMs, end)
    }

    private fun duration(file: File): Long = MediaMetadataRetriever().run {
        try {
            setDataSource(file.absolutePath)
            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
        } finally {
            release()
        }
    }

    /** Estrae l'audio dal video e lo consegna a blocchi: mono, 16 kHz. */
    private suspend fun decode(onAudio: suspend (FloatArray, Long) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
            } ?: error("Questo video non ha audio.")
            extractor.selectTrack(track)
            val input = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(input, null, null, 0)
            codec.start()

            var format = codec.outputFormat
            var resampler = Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    format = codec.outputFormat
                    resampler = Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                } else if (o >= 0) {
                    if (info.size > 0) {
                        val data = codec.getOutputBuffer(o)!!
                        data.position(info.offset).limit(info.offset + info.size)
                        val mono = toMono(floats(data, format), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        codec.releaseOutputBuffer(o, false)
                        onAudio(resampler.feed(mono), info.presentationTimeUs / 1000)
                    } else {
                        codec.releaseOutputBuffer(o, false)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    private fun floats(data: ByteBuffer, format: MediaFormat): FloatArray {
        data.order(ByteOrder.nativeOrder())
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
        return if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            FloatArray(data.remaining() / 4).also { data.asFloatBuffer().get(it) }
        } else {
            val shorts = ShortArray(data.remaining() / 2).also { data.asShortBuffer().get(it) }
            FloatArray(shorts.size) { shorts[it] / 32768f }
        }
    }
}
