package app.traduttore.simultaneo

import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.traduttore.simultaneo.databinding.ActivityPlayerBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

/**
 * Lettore video con doppiaggio sincronizzato. Ogni frase parte nel punto esatto del video;
 * se la voce tradotta è troppo lunga, il video aspetta che finisca. Quindi non si sfasa mai.
 */
class PlayerActivity : AppCompatActivity() {
    private lateinit var ui: ActivityPlayerBinding
    private lateinit var player: ExoPlayer
    private lateinit var voice: Voice
    private lateinit var translator: Translator
    private lateinit var dubber: VideoDubber
    private var speaking: Job? = null
    private var next = 0
    private var holding = false
    private var buffering = false
    private var failure: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(ui.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val uri = intent.data ?: return finish()

        voice = Voice(this)
        translator = Translator(this)
        dubber = VideoDubber(this, uri, voice, translator)
        player = ExoPlayer.Builder(this).setHandleAudioBecomingNoisy(true).build()
        ui.playerView.player = player
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(
                old: Player.PositionInfo, new: Player.PositionInfo, reason: Int,
            ) {
                if (reason != Player.DISCONTINUITY_REASON_SEEK) return
                speaking?.cancel()
                next = dubber.clips.indexOfFirst { it.startMs >= new.positionMs - 200 }
                    .let { if (it < 0) dubber.clips.size else it }
            }

            override fun onPlayWhenReadyChanged(play: Boolean, reason: Int) {
                if (holding) return
                if (play) voice.resume() else voice.pause()
            }
        })
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.play()

        lifecycleScope.launch {
            try {
                dubber.run()
            } catch (e: CancellationException) {
                if (!isActive) throw e
                failure = "tempo scaduto"
            } catch (e: Exception) {
                failure = e.message
            }
        }
        lifecycleScope.launch {
            while (true) {
                tick()
                delay(40)
            }
        }
    }

    /** Eseguito 25 volte al secondo: decide se far parlare la voce, avanzare o aspettare. */
    private fun tick() {
        failure?.let {
            hold()
            show("Errore: $it")
            return
        }
        val position = player.currentPosition
        // Se la scorta finisce, aspetta di averne almeno 12 secondi prima di ripartire.
        buffering = !dubber.finished && position > dubber.readyUntilMs - if (buffering) 12_000 else 500
        if (buffering) {
            hold()
            show("Preparo la traduzione… pronta fino a ${dubber.readyUntilMs / 1000} s")
            return
        }
        val clip = dubber.clips.getOrNull(next)
        val due = clip != null && position >= clip.startMs
        if (due && speaking?.isActive == true) {
            hold() // la frase precedente non è ancora finita: il video aspetta
            return
        }
        if (holding) {
            holding = false
            player.play()
        }
        if (due && player.playWhenReady) {
            next++
            speak(clip!!, dubber.clips.getOrNull(next))
        }
        player.volume = if (speaking?.isActive == true) 0.15f else 1f
    }

    private fun speak(clip: Clip, following: Clip?) {
        val slot = (following?.startMs ?: (clip.endMs + 500)) - clip.startMs
        show(clip.text)
        Log.d("Traduttore", "frase prevista a ${clip.startMs} ms, letta a ${player.currentPosition} ms")
        speaking = lifecycleScope.launch { voice.play(clip.file, voiceSpeed(clip.durationMs, slot)) }
    }

    private fun show(text: String) {
        if (ui.playerStatus.text.toString() != text) ui.playerStatus.text = text
    }

    private fun hold() {
        if (!holding && !player.playWhenReady) return // in pausa per scelta dell'utente
        holding = true
        player.pause()
    }

    override fun onStop() {
        super.onStop()
        if (::player.isInitialized) {
            holding = false
            player.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::player.isInitialized) {
            player.release()
            translator.close()
            voice.release()
            thread { Speech.release() } // libera la memoria senza bloccare lo schermo
        }
    }
}
