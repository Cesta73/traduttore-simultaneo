package app.traduttore.simultaneo

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ISSUER = "https://auth.openai.com"
private const val TOKEN_URL = "$ISSUER/api/accounts/oauth/token"
private const val RESOURCE = "https://api.openai.com/v1"
private const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
private const val FIRST_TIME_CLIENT = "dynamic_agent_client"

private val b64 = Base64.getUrlEncoder().withoutPadding()

fun randomToken(): String = b64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

fun pkceChallenge(verifier: String): String =
    b64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

/** Controlla che il token d'identità sia firmato da OpenAI e destinato proprio a noi. */
fun verifyIdToken(token: String, jwks: String, clientId: String, nonce: String, nowSec: Long): JSONObject {
    val parts = token.split(".")
    require(parts.size == 3) { "Token d'identità non valido" }
    fun decode(s: String) = Base64.getUrlDecoder().decode(s)
    val header = JSONObject(String(decode(parts[0])))
    require(header.getString("alg") == "RS256") { "Firma non supportata" }
    val keys = JSONObject(jwks).getJSONArray("keys")
    val key = (0 until keys.length()).map { keys.getJSONObject(it) }
        .firstOrNull { it.optString("kid") == header.getString("kid") } ?: error("Chiave OpenAI non trovata")
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(
        RSAPublicKeySpec(BigInteger(1, decode(key.getString("n"))), BigInteger(1, decode(key.getString("e"))))
    )
    val valid = Signature.getInstance("SHA256withRSA").run {
        initVerify(publicKey)
        update("${parts[0]}.${parts[1]}".toByteArray())
        verify(decode(parts[2]))
    }
    require(valid) { "Firma del token non valida" }

    val claims = JSONObject(String(decode(parts[1])))
    val audience = claims.optJSONArray("aud")
        ?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf(claims.optString("aud"))
    require(claims.getString("iss") == ISSUER) { "Emittente non valido" }
    require(clientId in audience) { "Destinatario non valido" }
    require(claims.getLong("exp") > nowSec) { "Token scaduto" }
    require(claims.optString("nonce") == nonce) { "Risposta non attesa" }
    return claims
}

/** I dati di un singolo tentativo di accesso. */
class LoginAttempt(val url: String, val redirect: String, val state: String, val nonce: String, val verifier: String)

/**
 * Accesso con "Sign in with ChatGPT", la procedura ufficiale di OpenAI per le app open source.
 * L'app non vede mai la password: riceve solo un permesso revocabile dalle impostazioni di ChatGPT.
 * Documentazione: https://developers.openai.com/siwc/token-sharing-open-source
 */
class ChatGptAuth(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("chatgpt", Context.MODE_PRIVATE)

    val connected get() = sp.contains("credentials")
    val email get() = sp.getString("email", "")!!
    val model get() = sp.getString("model", "")!!
    val effort get() = sp.getString("effort", "")!!

    fun selectModel(m: GptModel) = sp.edit { putString("model", m.slug); putString("effort", m.effort.orEmpty()) }

    /** Prepara l'indirizzo da aprire nel browser. */
    fun begin(port: Int): LoginAttempt {
        val host = sp.getString("host", null)
            ?: "urn:uuid:${UUID.randomUUID()}".also { sp.edit { putString("host", it) } }
        val savedClient = sp.getString("client", null)
        val state = randomToken()
        val nonce = randomToken()
        val verifier = randomToken()
        val redirect = "http://127.0.0.1:$port/auth/callback"
        val url = Uri.parse("$ISSUER/api/accounts/authorize").buildUpon()
            .appendQueryParameter("client_id", savedClient ?: FIRST_TIME_CLIENT)
            .appendQueryParameter("ext_agent_host_id", host)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", redirect)
            .appendQueryParameter("scope", "openid profile email offline_access resource.invoke $PLAN_SCOPE")
            .appendQueryParameter("resource", RESOURCE)
            .appendQueryParameter("state", state)
            .appendQueryParameter("nonce", nonce)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", pkceChallenge(verifier))
        if (savedClient == null) url.appendQueryParameter("agent_name_hint", "Traduttore Simultaneo")
        else if (email.isNotEmpty()) url.appendQueryParameter("login_hint", email)
        return LoginAttempt(url.build().toString(), redirect, state, nonce, verifier)
    }

    /** Completa l'accesso con la risposta arrivata dal browser. */
    fun finish(attempt: LoginAttempt, callback: Uri) {
        require(callback.getQueryParameter("state") == attempt.state) { "Risposta non attesa" }
        callback.getQueryParameter("error")?.let {
            error(if (it == "access_denied") "Accesso annullato" else "Accesso non riuscito: $it")
        }
        val code = callback.getQueryParameter("code") ?: error("Risposta incompleta")
        val saved = sp.getString("client", null)
        val received = callback.getQueryParameter("client_id")
        val client = if (saved == null) received ?: error("Registrazione incompleta") else {
            require(received == null || received == saved) { "Account diverso da quello salvato" }
            saved
        }
        val json = post(
            TOKEN_URL,
            mapOf(
                "grant_type" to "authorization_code", "client_id" to client, "code" to code,
                "code_verifier" to attempt.verifier, "redirect_uri" to attempt.redirect, "resource" to RESOURCE,
            ),
        )
        val jwks = URL("$ISSUER/.well-known/jwks.json").readText()
        val claims = verifyIdToken(
            json.getString("id_token"), jwks, client, attempt.nonce, System.currentTimeMillis() / 1000
        )
        val subject = sp.getString("subject", null)
        require(subject == null || subject == claims.getString("sub")) { "Account diverso da quello salvato" }
        sp.edit {
            putString("client", client)
            putString("subject", claims.getString("sub"))
            putString("email", claims.optString("email"))
        }
        check(PLAN_SCOPE in json.optString("scope").split(" ")) {
            "Hai effettuato l'accesso senza autorizzare l'uso del piano ChatGPT. Riprova e attiva quella voce."
        }
        save(json)
    }

    /** Restituisce un permesso valido, rinnovandolo se sta per scadere (dura un'ora). */
    suspend fun accessToken(rejected: String? = null): String = lock.withLock {
        val c = load()
        val fresh = c.getLong("expires_at") - System.currentTimeMillis() > 120_000
        if (fresh && c.getString("access_token") != rejected) return@withLock c.getString("access_token")
        val json = try {
            post(
                TOKEN_URL,
                mapOf(
                    "grant_type" to "refresh_token", "client_id" to sp.getString("client", "")!!,
                    "refresh_token" to c.getString("refresh_token"), "resource" to RESOURCE,
                ),
            )
        } catch (e: OAuthException) {
            if (e.code in EXPIRED) {
                sp.edit { remove("credentials") }
                error("accesso ChatGPT scaduto, ripetilo nelle Impostazioni")
            }
            throw e
        }
        if (!json.has("refresh_token")) json.put("refresh_token", c.getString("refresh_token"))
        save(json)
        json.getString("access_token")
    }

    /** Esce e chiede a OpenAI di annullare il permesso. Restituisce true se l'annullamento è confermato. */
    suspend fun logout(): Boolean = lock.withLock {
        val revoked = runCatching {
            post(
                "$ISSUER/api/accounts/oauth/revoke",
                mapOf(
                    "token" to load().getString("refresh_token"), "token_type_hint" to "refresh_token",
                    "client_id" to sp.getString("client", "")!!,
                ),
            )
        }.isSuccess
        sp.edit { remove("credentials"); remove("model"); remove("effort") }
        revoked
    }

    private fun post(url: String, form: Map<String, String>): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val body = form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode == 200) {
                return JSONObject(c.inputStream.bufferedReader().readText().ifBlank { "{}" })
            }
            val json = runCatching { JSONObject(c.errorStream.bufferedReader().readText()) }.getOrNull()
            val code = json?.optJSONObject("error")?.optString("code") ?: json?.optString("error").orEmpty()
            throw OAuthException(code, c.responseCode)
        } finally {
            c.disconnect()
        }
    }

    // --- Salvataggio cifrato: la chiave resta nel deposito sicuro di Android (Keystore). ---

    private fun save(json: JSONObject) {
        val c = JSONObject()
            .put("access_token", json.getString("access_token"))
            .put("refresh_token", json.getString("refresh_token"))
            .put("expires_at", System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val data = cipher.iv + cipher.doFinal(c.toString().toByteArray())
        sp.edit(commit = true) { putString("credentials", b64.encodeToString(data)) }
    }

    private fun load(): JSONObject {
        val data = Base64.getUrlDecoder().decode(sp.getString("credentials", null) ?: error("accesso ChatGPT mancante"))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, data, 0, 12)) }
        return JSONObject(String(cipher.doFinal(data, 12, data.size - 12)))
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("chatgpt", null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("chatgpt", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private class OAuthException(val code: String, status: Int) :
        Exception("accesso ChatGPT: ${code.ifEmpty { "errore $status" }}")

    private companion object {
        /** Un solo rinnovo alla volta: ogni rinnovo invalida il permesso precedente. */
        val lock = Mutex()
        val EXPIRED = setOf(
            "invalid_grant", "invalid_refresh_token", "token_expired",
            "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused",
        )
    }
}
