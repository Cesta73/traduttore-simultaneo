package app.traduttore.simultaneo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.traduttore.simultaneo.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

/** Schermata principale: scegli modalità e direzione, poi avvia. */
class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var prefs: Prefs

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasMicrophone()) start() else Live.status.value = "Senza il permesso per l'audio non posso tradurre."
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val data = it.data
        if (it.resultCode == RESULT_OK && data != null) TranslateService.start(this, data)
        else Live.status.value = "Permesso di cattura non concesso."
    }
    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) startActivity(
            Intent(this, PlayerActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)

        ui.modeGroup.check(if (prefs.mode == Mode.LIVE) R.id.modeLive else R.id.modeDevice)
        ui.dirGroup.check(if (prefs.direction == Direction.IT_EN) R.id.dirItEn else R.id.dirEnIt)
        ui.syncSwitch.isChecked = prefs.sync
        ui.speakerSwitch.isChecked = prefs.speaker
        for (b in listOf(ui.modeDevice, ui.modeLive)) b.maxLines = 2
        showMode()

        ui.modeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                prefs.mode = if (id == R.id.modeLive) Mode.LIVE else Mode.DEVICE
                showMode()
            }
        }
        // La direzione si può cambiare anche mentre traduce: vale dalla frase successiva.
        ui.dirGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) prefs.direction = if (id == R.id.dirItEn) Direction.IT_EN else Direction.EN_IT
        }
        ui.syncSwitch.setOnCheckedChangeListener { _, on -> prefs.sync = on }
        ui.speakerSwitch.setOnCheckedChangeListener { _, on -> prefs.speaker = on }
        ui.settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        ui.startStop.setOnClickListener { if (Live.running.value) TranslateService.stop(this) else start() }
        ui.openVideo.setOnClickListener { if (modelReady()) pickVideo.launch(arrayOf("video/*", "audio/*")) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Live.status.collect { ui.status.text = it } }
                launch {
                    Live.running.collect { on ->
                        ui.startStop.text = if (on) "Ferma" else "Avvia traduzione"
                        ui.modeDevice.isEnabled = !on
                        ui.modeLive.isEnabled = !on
                        ui.openVideo.isEnabled = !on
                        ui.settings.isEnabled = !on
                    }
                }
                launch {
                    Live.lines.collect { lines ->
                        ui.log.text = lines.joinToString("\n\n") {
                            "${it.original}\n→ ${it.translated}\n[${it.engine}]"
                        }
                        ui.logScroll.post { ui.logScroll.fullScroll(View.FOCUS_DOWN) }
                    }
                }
            }
        }
    }

    private fun showMode() {
        val live = prefs.mode == Mode.LIVE
        ui.syncSwitch.isVisible = !live
        ui.openVideo.isVisible = !live
        ui.speakerSwitch.isVisible = live
    }

    private fun hasMicrophone() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    private fun modelReady(): Boolean {
        val ready = ModelStore(this).isReady(prefs.speechModel)
        if (!ready) {
            Live.status.value = "Prima scarica il riconoscimento vocale (punto 1)."
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        return ready
    }

    private fun start() {
        if (!modelReady()) return
        if (!hasMicrophone()) {
            val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
            return permissions.launch(wanted.toTypedArray())
        }
        if (prefs.mode == Mode.LIVE) {
            TranslateService.start(this, null)
        } else {
            val manager = getSystemService(MediaProjectionManager::class.java)
            projection.launch(
                if (Build.VERSION.SDK_INT >= 34)
                    manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                else manager.createScreenCaptureIntent()
            )
        }
    }
}
