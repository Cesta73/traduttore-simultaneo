package app.traduttore.simultaneo

import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Il cuore dell'app: ascolta (video o microfono), taglia in frasi, trascrive, traduce, parla.
 * Continua a funzionare anche quando passi a YouTube o a un'altra app.
 */
class TranslateService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var projection: MediaProjection? = null
    private lateinit var audio: AudioManager
    private lateinit var prefs: Prefs
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AudioManager::class.java)
        prefs = Prefs(this)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "traduttore:attivo")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (job != null) return START_NOT_STICKY
        val live = prefs.mode == Mode.LIVE
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TranslateService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE
        )
        ServiceCompat.startForeground(
            this, 1, notification(this, if (live) "Ascolto il microfono" else "Ascolto l'audio del telefono", stop),
            if (live) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
        if (!live) {
            val data = IntentCompat.getParcelableExtra(intent, "data", Intent::class.java)!!
            projection = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, data)!!.apply {
                    registerCallback(object : MediaProjection.Callback() {
                        override fun onStop() = stopSelf() // l'utente (o il blocco schermo) ha tolto il permesso
                    }, Handler(Looper.getMainLooper()))
                }
        }
        wakeLock.acquire(6 * 60 * 60_000L)
        Live.running.value = true
        Live.lines.value = emptyList()
        job = scope.launch {
            try {
                run(live)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Live.status.value = "Errore: ${e.message}"
                failed = true
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private var failed = false

    private suspend fun run(live: Boolean) {
        Live.status.value = "Preparo il riconoscimento vocale…"
        val voice = Voice(this)
        val translator = Translator(this)
        // Dal vivo: frasi intere, per capire meglio. Video: frasi più brevi, per restare vicini all'immagine.
        val segmenter = if (live) Segmenter(this, minSilence = 0.9f, maxSpeech = 20f)
        else Segmenter(this, minSilence = 0.5f, maxSpeech = 8f)
        var recorder: AudioRecord? = null
        val media = MediaControl()
        try {
            Speech.load(this, prefs.direction)
            voice.prepare(prefs.direction)
            recorder = createRecorder(live)
            recorder.startRecording()
            listeningStatus(live, media)
            val queue = Channel<Segment>(Channel.UNLIMITED)
            coroutineScope {
                launch(Dispatchers.IO) { capture(recorder, segmenter, queue, voice, live, media, this) }
                for (segment in queue) {
                    try {
                        handle(segment, voice, translator, live, media)
                    } catch (e: CancellationException) {
                        // Una scadenza della voce non deve fermare tutto; l'arresto dell'utente sì.
                        if (!isActive) throw e
                        Live.status.value = "Frase saltata: tempo scaduto."
                    } catch (e: Exception) {
                        Live.status.value = "Frase saltata: ${e.message}"
                    } finally {
                        media.segmentDone()
                    }
                }
            }
        } finally {
            media.resumeIfPaused()
            recorder?.release()
            segmenter.release()
            translator.close()
            voice.release()
            Speech.release()
        }
    }

    private fun listeningStatus(live: Boolean, media: MediaControl) {
        val out = if (audio.headphonesConnected()) "cuffie collegate" else "ATTENZIONE: nessuna cuffia collegata"
        Live.status.value = when {
            live -> "In ascolto dal microfono ($out)."
            media.syncLost -> "In ascolto ($out). Quest'app non accetta la pausa: continuo senza sincronia."
            else -> "In ascolto ($out). Ora apri il video e premi play."
        }
    }

    private suspend fun handle(
        segment: Segment, voice: Voice, translator: Translator, live: Boolean, media: MediaControl,
    ) {
        val direction = prefs.direction
        val t0 = SystemClock.elapsedRealtime()
        val text = Speech.transcribe(this, segment.samples, direction)
        val t1 = SystemClock.elapsedRealtime()
        if (text.none { it.isLetterOrDigit() }) return
        Live.status.value = "Traduco…"
        val translated = translator.translate(text, direction)
        Live.add(Line(text, translated.text, translated.engine))
        val t2 = SystemClock.elapsedRealtime()
        val file = voice.synthesize(translated.text, direction)
        Log.d(
            "Traduttore", "audio ${segment.samples.size * 1000L / SAMPLE_RATE} ms, trascrizione ${t1 - t0} ms, " +
                "traduzione ${t2 - t1} ms, voce ${SystemClock.elapsedRealtime() - t2} ms"
        )
        try {
            Live.status.value = "Parlo…"
            // In modalità continua, se si accumula ritardo la voce accelera un po'.
            val speed = if (!live && !media.paused && media.pending > 2) 1.25f else 1f
            media.speakingNow = true
            voice.play(file, speed, speaker = live && prefs.speaker, duck = !live && !media.paused)
        } finally {
            media.speakingNow = false
            file.delete()
        }
        listeningStatus(live, media)
    }

    /** Legge l'audio senza interruzioni e mette in coda le frasi complete. */
    private suspend fun capture(
        recorder: AudioRecord, segmenter: Segmenter, queue: Channel<Segment>,
        voice: Voice, live: Boolean, media: MediaControl, scope: CoroutineScope,
    ) {
        val buffer = ShortArray(512)
        var quietUntil = 0L
        var silentSince = SystemClock.elapsedRealtime()
        var warned = false
        while (scope.isActive) {
            val n = recorder.read(buffer, 0, buffer.size)
            check(n >= 0) { "l'audio si è interrotto (codice $n)" }
            val now = SystemClock.elapsedRealtime()

            if (live) {
                // Senza cuffie il microfono sentirebbe la nostra stessa voce: la ignoriamo.
                if (voice.speaking && (prefs.speaker || !audio.headphonesConnected())) quietUntil = now + 400
                if (now < quietUntil) buffer.fill(0)
            } else {
                val silent = (0 until n).all { abs(buffer[it].toInt()) < 4 }
                if (!silent) silentSince = now
                // Video in pausa: il silenzio non conta, altrimenti spezzerebbe la frase a metà.
                if (silent && media.paused) { silentSince = now; continue }
                if (!warned && now - silentSince > 8_000 && audio.isMusicActive && !voice.speaking) {
                    warned = true
                    Live.status.value = "Non arriva audio: quest'app probabilmente blocca la cattura."
                }
            }
            val samples = FloatArray(n) { buffer[it] / 32768f }
            for (s in segmenter.feed(samples)) {
                media.segmentReady(scope, sync = !live && prefs.sync)
                queue.send(s)
            }
        }
    }

    @SuppressLint("MissingPermission") // richiesto da MainActivity prima di avviare il servizio
    private fun createRecorder(live: Boolean): AudioRecord {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val builder = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(SAMPLE_RATE * 2 * 4)
        if (live) builder.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        else builder.setAudioPlaybackCaptureConfig(
            AudioPlaybackCaptureConfiguration.Builder(projection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
        )
        val recorder = builder.build()
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "non riesco ad aprire l'audio" }
        if (live) {
            // Il microfono del telefono: usare quello Bluetooth abbasserebbe la qualità delle cuffie.
            audio.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                ?.let { recorder.setPreferredDevice(it) }
        }
        return recorder
    }

    /**
     * Sincronia con le altre app: come il tasto play/pausa delle cuffie, ferma il video
     * mentre la traduzione viene letta e poi lo fa ripartire.
     */
    private inner class MediaControl {
        @Volatile var paused = false
            private set
        @Volatile var pending = 0
            private set
        @Volatile var speakingNow = false
        private var failures = 0

        /** Dopo tre pause ignorate di fila smette di provarci. */
        val syncLost get() = failures >= 3

        @Synchronized
        fun segmentReady(scope: CoroutineScope, sync: Boolean) {
            pending++
            if (!sync || syncLost || paused) return
            // Già fermo (finito o messo in pausa da te): non toccarlo, altrimenti ripartirebbe da solo.
            if (!audio.isMusicActive) return
            paused = true
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            scope.launch {
                delay(2_500)
                checkPause()
            }
        }

        @Synchronized
        private fun checkPause() {
            if (!paused) return
            if (audio.isMusicActive && !speakingNow) {
                failures++
                paused = false
            } else {
                failures = 0
            }
        }

        @Synchronized
        fun segmentDone() {
            pending--
            if (pending == 0) resumeIfPaused()
        }

        @Synchronized
        fun resumeIfPaused() {
            if (!paused) return
            paused = false
            key(KeyEvent.KEYCODE_MEDIA_PLAY)
        }

        private fun key(code: Int) {
            Log.d("Traduttore", if (code == KeyEvent.KEYCODE_MEDIA_PAUSE) "video in pausa" else "video riparte")
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
    }

    override fun onDestroy() {
        val hadError = failed
        scope.cancel()
        projection?.stop()
        if (wakeLock.isHeld) wakeLock.release()
        if (!hadError) Live.status.value = "Fermo."
        Live.running.value = false
        getSystemService(NotificationManager::class.java).cancel(1)
        super.onDestroy()
    }

    companion object {
        const val STOP = "stop"

        fun start(context: Context, projectionData: Intent?) = context.startForegroundService(
            Intent(context, TranslateService::class.java).putExtra("data", projectionData)
        )

        fun stop(context: Context) = context.stopService(Intent(context, TranslateService::class.java))
    }
}
