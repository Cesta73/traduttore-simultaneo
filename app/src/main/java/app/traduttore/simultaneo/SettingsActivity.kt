package app.traduttore.simultaneo

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.traduttore.simultaneo.databinding.ActivitySettingsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Preparazione iniziale: riconoscimento vocale, account ChatGPT, voce. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var ui: ActivitySettingsBinding
    private lateinit var prefs: Prefs
    private lateinit var store: ModelStore
    private lateinit var auth: ChatGptAuth
    private var pollError = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        store = ModelStore(this)
        auth = ChatGptAuth(this)
        ui = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(ui.root)

        ui.modelGroup.check(if (prefs.speechModel == SpeechModel.LIGHT) R.id.modelLight else R.id.modelAccurate)
        ui.modelGroup.setOnCheckedChangeListener { _, id ->
            prefs.speechModel = if (id == R.id.modelLight) SpeechModel.LIGHT else SpeechModel.ACCURATE
            pollError = ""
        }
        ui.download.setOnClickListener {
            pollError = ""
            store.startDownload(prefs.speechModel)
        }

        ui.login.setOnClickListener { startForegroundService(Intent(this, LoginService::class.java)) }
        ui.useChatGpt.isChecked = prefs.useChatGpt
        ui.useChatGpt.setOnCheckedChangeListener { _, on -> prefs.useChatGpt = on }
        ui.usage.setOnClickListener { openUsage() }
        ui.logout.setOnClickListener {
            lifecycleScope.launch {
                val revoked = withContext(Dispatchers.IO) { auth.logout() }
                showAccount(
                    if (revoked) "Uscita completata."
                    else "Uscita dal telefono completata. Per sicurezza scollega l'app anche dalle impostazioni di ChatGPT."
                )
            }
        }
        ui.downloadMt.setOnClickListener {
            task(ui.accountStatus, "Scarico la traduzione offline…", "Traduzione offline pronta.") {
                OfflineTranslator().run { try { download() } finally { close() } }
            }
        }

        ui.testVoice.setOnClickListener {
            task(ui.voiceStatus, "Provo la voce…", "Se hai sentito la frase, la voce funziona.") {
                val voice = Voice(this)
                try {
                    val d = prefs.direction
                    val text = if (d == Direction.EN_IT) "Ciao, questa è la voce della traduzione."
                    else "Hello, this is the translation voice."
                    voice.play(voice.synthesize(text, d))
                } finally {
                    voice.release()
                }
            }
        }
        ui.voiceSettings.setOnClickListener {
            runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                .onFailure { ui.voiceStatus.text = "Cerca \"Sintesi vocale\" nelle impostazioni del telefono." }
        }

        showAccount("")
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { pollDownload() }
                launch {
                    LoginService.result.collect {
                        showAccount(it)
                        if (it == "Accesso riuscito.") welcome()
                    }
                }
            }
        }
    }

    private suspend fun pollDownload() {
        while (true) {
            val model = prefs.speechModel
            val text = when {
                store.isDownloading(model) -> try {
                    val percent = withContext(Dispatchers.IO) { store.poll(model) }
                    if (percent < 100) "Scarico: $percent%" else "Pronto."
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    pollError = e.message.orEmpty()
                    pollError
                }
                store.isReady(model) -> "Pronto."
                else -> pollError.ifEmpty { "Da scaricare (meglio con il Wi-Fi)." }
            }
            ui.downloadStatus.text = text
            ui.download.isEnabled = !store.isDownloading(model) && !store.isReady(model)
            delay(1_000)
        }
    }

    private fun showAccount(message: String) {
        val on = auth.connected
        ui.login.isVisible = !on
        ui.accountBox.isVisible = on
        val state = if (on) "Using ChatGPT plan: ${auth.email}"
        else "ChatGPT non collegato: per ora si usa la traduzione offline, meno accurata."
        ui.accountStatus.text = if (message.isEmpty()) state else "$message\n$state"
        if (on) loadModels()
    }

    private fun loadModels() = lifecycleScope.launch {
        val models = try {
            ChatGptClient(auth).models()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ui.accountStatus.append("\nElenco modelli non disponibile: ${e.message}")
            return@launch
        }
        if (models.none { it.slug == auth.model }) pickDefault(models)?.let { auth.selectModel(it) }
        ui.gptModel.adapter = ArrayAdapter(
            this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, models.map { it.name }
        )
        ui.gptModel.setSelection(models.indexOfFirst { it.slug == auth.model }.coerceAtLeast(0))
        ui.gptModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) =
                auth.selectModel(models[position])
            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
    }

    private fun welcome() {
        LoginService.result.value = ""
        MaterialAlertDialogBuilder(this)
            .setTitle("Stai usando il tuo piano ChatGPT")
            .setMessage(
                "Le traduzioni consumano l'utilizzo incluso nel tuo piano. Puoi controllarlo e limitarlo " +
                    "nelle impostazioni di ChatGPT. Per non spendere mai di più, lascia disattivato l'uso dei crediti."
            )
            .setPositiveButton("Ho capito", null)
            .setNeutralButton("Gestisci utilizzo") { _, _ -> openUsage() }
            .show()
    }

    private fun openUsage() =
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/settings/usage")))

    private fun task(out: android.widget.TextView, start: String, end: String, block: suspend () -> Unit) {
        out.text = start
        lifecycleScope.launch {
            out.text = try {
                block()
                end
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                "Tempo scaduto, riprova."
            } catch (e: Exception) {
                "Errore: ${e.message}"
            }
        }
    }
}
