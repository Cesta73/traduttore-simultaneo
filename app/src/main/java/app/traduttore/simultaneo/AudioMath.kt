package app.traduttore.simultaneo

/** Converte audio mono da una frequenza qualsiasi a 16 kHz, un blocco alla volta. */
class Resampler(sourceRate: Int) {
    private val ratio = sourceRate.toDouble() / SAMPLE_RATE
    private var pending = FloatArray(0)
    private var pos = 0.0

    fun feed(input: FloatArray): FloatArray {
        val data = pending + input
        val out = FloatArray(((data.size - pos) / ratio).toInt().coerceAtLeast(0) + 1)
        var n = 0
        while (pos + ratio <= data.size) {
            // La media dei campioni nella finestra evita i disturbi più evidenti.
            val from = pos.toInt()
            val to = (pos + ratio).toInt().coerceIn(from + 1, data.size)
            var sum = 0f
            for (i in from until to) sum += data[i]
            out[n++] = sum / (to - from)
            pos += ratio
        }
        val keep = pos.toInt().coerceAtMost(data.size)
        pending = data.copyOfRange(keep, data.size)
        pos -= keep
        return out.copyOf(n)
    }
}

/** Unisce i canali (sinistro, destro...) in uno solo. */
fun toMono(interleaved: FloatArray, channels: Int): FloatArray {
    if (channels == 1) return interleaved
    return FloatArray(interleaved.size / channels) { f ->
        var sum = 0f
        for (c in 0 until channels) sum += interleaved[f * channels + c]
        sum / channels
    }
}

/**
 * Quanto accelerare la voce perché entri nello spazio disponibile.
 * Oltre 1,3 volte si capisce male: in quel caso sarà il video ad aspettare.
 */
fun voiceSpeed(voiceMs: Long, slotMs: Long): Float =
    if (slotMs <= 0) 1.3f else (voiceMs.toFloat() / slotMs).coerceIn(1f, 1.3f)
