package app.traduttore.simultaneo

import android.content.Context
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import com.google.mlkit.nl.translate.Translator as MlKitTranslator

class Translated(val text: String, val engine: String)

/** Traduzione di riserva, senza internet: Google ML Kit sul telefono. */
class OfflineTranslator {
    private val clients = HashMap<Direction, MlKitTranslator>()

    private fun client(d: Direction) = clients.getOrPut(d) {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.fromLanguageTag(d.from.language)!!)
                .setTargetLanguage(TranslateLanguage.fromLanguageTag(d.to.language)!!)
                .build()
        )
    }

    suspend fun download() {
        Direction.entries.forEach { client(it).downloadModelIfNeeded().await() }
    }

    suspend fun translate(text: String, d: Direction): String {
        client(d).downloadModelIfNeeded().await()
        return client(d).translate(text).await()
    }

    fun close() = clients.values.forEach { it.close() }
}

/** Usa ChatGPT quando può; altrimenti passa da solo alla traduzione offline. */
class Translator(context: Context) {
    private val prefs = Prefs(context)
    private val chatGpt = ChatGptClient(ChatGptAuth(context))
    private val offline = OfflineTranslator()
    private val history = ArrayDeque<String>()
    private var retryAfter = 0L

    suspend fun translate(text: String, d: Direction): Translated {
        var reason = ""
        if (prefs.useChatGpt && chatGpt.auth.connected) {
            if (System.currentTimeMillis() >= retryAfter) {
                try {
                    val out = withTimeout(20_000) { chatGpt.translate(text, d, history.toList()) }
                    remember(text)
                    return Translated(out, "ChatGPT")
                } catch (e: UsageLimitException) {
                    retryAfter = System.currentTimeMillis() + 10 * 60_000
                    reason = ": limite del piano ChatGPT raggiunto"
                } catch (e: Exception) {
                    // La scadenza dei 20 secondi è un guasto; l'arresto chiesto dall'utente no.
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    retryAfter = System.currentTimeMillis() + 15_000
                    reason = ": ${e.message}"
                }
            } else {
                reason = ": ChatGPT in pausa"
            }
        }
        remember(text)
        return Translated(offline.translate(text, d), "offline$reason")
    }

    private fun remember(text: String) {
        history.addLast(text)
        while (history.size > 6) history.removeFirst()
    }

    fun close() = offline.close()
}
