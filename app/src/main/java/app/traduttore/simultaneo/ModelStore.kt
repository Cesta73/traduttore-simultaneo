package app.traduttore.simultaneo

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import java.io.File
import java.security.MessageDigest

class ModelFile(val name: String, val size: Long, val sha256: String)

/** I due modelli di riconoscimento vocale disponibili. Funzionano entrambi senza internet. */
enum class SpeechModel(val baseUrl: String, val files: List<ModelFile>) {
    /** NVIDIA Parakeet TDT 0.6B v3: 25 lingue europee, compresi italiano e inglese. */
    ACCURATE(
        "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/" +
            "1b9656b62082e659d631466eedad15e7fa75b2e0/",
        listOf(
            ModelFile("encoder.int8.onnx", 653312901, "75746d7d8c3c386eb12e4a853f97bc821c577f2635aba078777ed3466c5dfd2f"),
            ModelFile("decoder.int8.onnx", 11845274, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
            ModelFile("joiner.int8.onnx", 6355277, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
            ModelFile("tokens.txt", 93939, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
        ),
    ),

    /** OpenAI Whisper base: più piccolo, per telefoni con poca memoria. */
    LIGHT(
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/" +
            "bb53ee204431c90d314c1cc08d28d23e5b7927cc/",
        listOf(
            ModelFile("base-encoder.int8.onnx", 29120534, "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11"),
            ModelFile("base-decoder.int8.onnx", 130672026, "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d"),
            ModelFile("base-tokens.txt", 816730, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
        ),
    ),
}

/** Scarica i modelli con il gestore download di Android e ne controlla l'integrità. */
class ModelStore(private val context: Context) {
    private val sp = Prefs(context).sp
    private val dm = context.getSystemService(DownloadManager::class.java)

    fun file(model: SpeechModel, name: String) =
        File(context.getExternalFilesDir("models/${model.name}"), name)

    fun isReady(model: SpeechModel) = sp.getBoolean("ok_${model.name}", false) &&
        model.files.all { file(model, it.name).length() == it.size }

    fun startDownload(model: SpeechModel) {
        cancel(model)
        val ids = model.files.map { f ->
            file(model, f.name).delete()
            dm.enqueue(
                DownloadManager.Request(Uri.parse(model.baseUrl + f.name))
                    .setTitle("Riconoscimento vocale: ${f.name}")
                    .setDestinationInExternalFilesDir(context, "models/${model.name}", f.name)
            )
        }
        sp.edit { putString("dl_${model.name}", ids.joinToString(",")) }
    }

    private fun ids(model: SpeechModel): LongArray =
        sp.getString("dl_${model.name}", "")!!.split(",").mapNotNull { it.toLongOrNull() }.toLongArray()

    fun isDownloading(model: SpeechModel) = ids(model).isNotEmpty()

    private fun cancel(model: SpeechModel) {
        ids(model).takeIf { it.isNotEmpty() }?.let { dm.remove(*it) }
        sp.edit { remove("dl_${model.name}"); remove("ok_${model.name}") }
    }

    /**
     * Controlla lo scaricamento in corso. Restituisce la percentuale, oppure 100 quando
     * i file sono stati verificati. Lancia un errore se qualcosa è andato storto.
     */
    fun poll(model: SpeechModel): Int {
        var done = 0L
        var allDone = true
        var found = 0
        dm.query(DownloadManager.Query().setFilterById(*ids(model))).use { c ->
            while (c.moveToNext()) {
                found++
                done += c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                when (c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                    DownloadManager.STATUS_SUCCESSFUL -> Unit
                    DownloadManager.STATUS_FAILED -> {
                        cancel(model)
                        error("Download non riuscito. Controlla internet e lo spazio libero, poi riprova.")
                    }
                    else -> allDone = false
                }
            }
        }
        if (found != model.files.size) {
            cancel(model)
            error("Download annullato.")
        }
        if (!allDone) return (done * 100 / model.files.sumOf { it.size }).toInt().coerceIn(0, 99)

        for (f in model.files) {
            if (sha256(file(model, f.name)) != f.sha256) {
                cancel(model)
                error("Il file ${f.name} è danneggiato. Riprova il download.")
            }
        }
        sp.edit { remove("dl_${model.name}"); putBoolean("ok_${model.name}", true) }
        return 100
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
