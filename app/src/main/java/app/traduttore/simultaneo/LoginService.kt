package app.traduttore.simultaneo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.net.InetAddress
import java.net.ServerSocket

fun notification(context: Context, text: String, stop: PendingIntent? = null): Notification {
    val channel = "attivo"
    context.getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(channel, "Traduzione attiva", NotificationManager.IMPORTANCE_LOW)
    )
    val open = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )
    return NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Traduttore Simultaneo")
        .setContentText(text)
        .setContentIntent(open)
        .setOngoing(true)
        .apply { if (stop != null) addAction(0, "Ferma", stop) }
        .build()
}

/**
 * Mentre fai l'accesso nel browser, resta in ascolto sul telefono stesso (127.0.0.1) per
 * ricevere la risposta di OpenAI. È un servizio perché Android congela le app in secondo piano.
 */
class LoginService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: ServerSocket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this, 2, notification(this, "Accesso a ChatGPT in corso"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        server?.close()
        val socket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).also { server = it }
        socket.soTimeout = 10 * 60_000
        val auth = ChatGptAuth(this)
        val attempt = auth.begin(socket.localPort)
        result.value = "Completa l'accesso nel browser."
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(attempt.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        scope.launch {
            val message = try {
                waitForCallback(socket, auth, attempt)
                "Accesso riuscito."
            } catch (e: Exception) {
                if (server !== socket) return@launch // sostituito da un nuovo tentativo
                e.message ?: "Accesso non riuscito"
            } finally {
                socket.close()
            }
            result.value = message
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun waitForCallback(socket: ServerSocket, auth: ChatGptAuth, attempt: LoginAttempt) {
        while (true) {
            socket.accept().use { client ->
                client.soTimeout = 5_000
                val path = runCatching { client.getInputStream().bufferedReader().readLine() }.getOrNull()
                    ?.split(" ")?.getOrNull(1).orEmpty()
                val uri = Uri.parse("http://127.0.0.1$path")
                // Ignora le richieste estranee (per esempio l'icona della pagina).
                if (uri.path != "/auth/callback" || uri.getQueryParameter("state") != attempt.state) {
                    client.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    return@use
                }
                val error = runCatching { auth.finish(attempt, uri) }.exceptionOrNull()
                val text = if (error == null) "Accesso riuscito. Torna all'app Traduttore Simultaneo."
                else "Accesso non riuscito. Torna all'app per i dettagli."
                val page = ("<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>" +
                    "<body style='font:20px sans-serif;padding:2em'>$text").toByteArray()
                client.getOutputStream().apply {
                    write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${page.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    write(page)
                    flush()
                }
                if (error != null) throw error
                return
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        server?.close()
        super.onDestroy()
    }

    companion object {
        val result = MutableStateFlow("")
    }
}
