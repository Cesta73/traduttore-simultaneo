package app.traduttore.simultaneo

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** Voce sintetizzata di Android: prima crea un file audio, poi lo riproduce nelle cuffie. */
class Voice(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val ready = CompletableDeferred<Boolean>()
    private val tts = TextToSpeech(context.applicationContext) {
        ready.complete(it == TextToSpeech.SUCCESS)
    }

    // "ASSISTANT" non viene catturato dalla nostra stessa cattura audio: niente eco.
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes).build()

    @Volatile private var player: MediaPlayer? = null
    @Volatile var speaking = false
        private set

    /** Controlla che la voce per la lingua richiesta sia installata. */
    suspend fun prepare(direction: Direction) {
        check(withTimeout(15_000) { ready.await() }) {
            "La sintesi vocale di Android non è disponibile: installa \"Servizi vocali di Google\"."
        }
        check(tts.setLanguage(direction.to) >= TextToSpeech.LANG_AVAILABLE) {
            "Manca la voce in ${direction.to.getDisplayLanguage(java.util.Locale.ITALY)}: " +
                "Impostazioni, punto 3, Impostazioni voce di Android."
        }
        // Se la voce predefinita ha bisogno di internet, ne usa una già presente sul telefono.
        if (tts.voice?.let { usable(it) } != true) {
            tts.voices?.filter { it.locale.language == direction.to.language && usable(it) }
                ?.maxByOrNull { it.quality }?.let { tts.voice = it }
        }
    }

    private fun usable(v: android.speech.tts.Voice) = !v.isNetworkConnectionRequired &&
        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty()

    suspend fun synthesize(text: String, direction: Direction): File {
        prepare(direction)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = Unit
            override fun onDone(id: String) { waiting.remove(id)?.complete(Unit) }
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(id: String) = onError(id, 0)
            override fun onError(id: String, code: Int) {
                waiting.remove(id)?.completeExceptionally(IllegalStateException(describe(code)))
            }
        })
        val id = UUID.randomUUID().toString()
        val file = File(context.cacheDir, "voce-$id.wav")
        val done = CompletableDeferred<Unit>().also { waiting[id] = it }
        val code = tts.synthesizeToFile(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), null, file, id)
        check(code == TextToSpeech.SUCCESS) { "La voce non risponde." }
        withTimeout(20_000) { done.await() }
        return file
    }

    private fun describe(code: Int) = when (code) {
        TextToSpeech.ERROR_NOT_INSTALLED_YET, TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT ->
            "la voce non è ancora sul telefono. Installala da Impostazioni, punto 3, Impostazioni voce di Android."
        else -> "errore della voce ($code)"
    }

    /** Riproduce il file e ritorna quando la voce ha finito. */
    suspend fun play(file: File, speed: Float = 1f, speaker: Boolean = false, duck: Boolean = false) {
        speaking = true
        if (duck) audio.requestAudioFocus(focus) // abbassa il volume del video
        val p = MediaPlayer()
        try {
            p.setAudioAttributes(attributes)
            p.setDataSource(file.absolutePath)
            if (speaker) {
                audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { p.setPreferredDevice(it) }
            }
            p.prepare()
            suspendCancellableCoroutine { cont ->
                p.setOnCompletionListener { if (cont.isActive) cont.resume(Unit) }
                p.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(Unit); true }
                player = p
                p.start()
                if (speed != 1f) p.playbackParams = p.playbackParams.setSpeed(speed)
            }
        } finally {
            player = null
            p.release()
            if (duck) audio.abandonAudioFocusRequest(focus)
            speaking = false
        }
    }

    fun pause() = runCatching { player?.pause() }
    fun resume() = runCatching { player?.start() }

    fun release() {
        tts.shutdown()
        context.cacheDir.listFiles { f -> f.name.startsWith("voce-") }?.forEach { it.delete() }
    }
}
