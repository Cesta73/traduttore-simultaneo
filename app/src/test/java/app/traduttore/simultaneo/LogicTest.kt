package app.traduttore.simultaneo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class LogicTest {
    @Test fun `il ricampionamento a blocchi conserva durata e frequenza`() {
        for (rate in listOf(44100, 48000, 16000, 8000)) {
            val r = Resampler(rate)
            val out = ArrayList<Float>()
            val source = FloatArray(rate * 2) { sin(2 * PI * 200 * it / rate).toFloat() }
            source.toList().chunked(1024).forEach { out += r.feed(it.toFloatArray()).toList() }
            assertTrue("$rate: ${out.size}", abs(out.size - 32000) <= 2)
            val crossings = out.zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
            assertTrue("$rate: $crossings", crossings in 398..401)
        }
    }

    @Test fun `stereo diventa mono`() =
        assertEquals(listOf(0.5f, -0.5f), toMono(floatArrayOf(1f, 0f, -1f, 0f), 2).toList())

    @Test fun `la voce accelera solo quando serve e mai troppo`() {
        assertEquals(1f, voiceSpeed(1000, 3000))
        assertEquals(1.2f, voiceSpeed(1200, 1000), 0.001f)
        assertEquals(1.3f, voiceSpeed(9000, 1000))
        assertEquals(1.3f, voiceSpeed(1000, 0))
    }

    @Test fun `legge la risposta a flusso solo se completa`() {
        val r = StreamReader()
        r.line("event: response.output_text.delta")
        r.line("""data: {"type":"response.output_text.delta","delta":"Buon"}""")
        r.line("""data: {"type":"response.output_text.delta","delta":"giorno"}""")
        assertThrows(IllegalStateException::class.java) { r.result() }
        r.line("""data: {"type":"response.completed","response":{}}""")
        assertEquals("Buongiorno", r.result())
    }

    @Test fun `riconosce il limite del piano anche a risposta iniziata`() {
        assertThrows(UsageLimitException::class.java) {
            StreamReader().line(
                """data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}"""
            )
        }
    }

    @Test fun `la richiesta rispetta i vincoli di OpenAI`() {
        val body = requestBody("m", "low", "Hi \"there\"", Direction.EN_IT, listOf("before"))
        assertFalse(body.getBoolean("store"))
        assertTrue(body.getBoolean("stream"))
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        for (k in listOf("temperature", "max_output_tokens", "previous_response_id")) assertFalse(body.has(k))
        val content = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
        assertEquals("Hi \"there\"", content.getString("text"))
        assertTrue(body.getString("instructions").contains("from English to Italian"))
    }

    @Test fun `sceglie il modello leggero e il ragionamento minimo`() {
        val models = parseModels(
            """{"models":[
            {"slug":"gpt-a-sol","display_name":"Sol","visibility":"list"},
            {"slug":"gpt-hidden-luna","visibility":"hide"},
            {"slug":"gpt-a-luna","visibility":"list","supported_reasoning_levels":[{"effort":"high"},{"effort":"low"}]}]}"""
        )
        assertEquals(listOf("gpt-a-sol", "gpt-a-luna"), models.map { it.slug })
        assertEquals("low", pickDefault(models)!!.effort)
        assertEquals(null, models[0].effort)
    }

    @Test fun `PKCE come nell'esempio dello standard RFC 7636`() = assertEquals(
        "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
        pkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
    )

    @Test fun `accetta solo token d'identita autentici`() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val good = """{"iss":"https://auth.openai.com","aud":["c1"],"exp":2000,"nonce":"n","sub":"u"}"""
        assertEquals("u", verifyIdToken(jwt(good, pair), jwks(pair), "c1", "n", 1000).getString("sub"))
        fun rejected(token: String, client: String = "c1", nonce: String = "n", now: Long = 1000) {
            assertThrows(IllegalArgumentException::class.java) {
                verifyIdToken(token, jwks(pair), client, nonce, now)
            }
        }
        rejected(jwt(good, pair), client = "altro")
        rejected(jwt(good, pair), nonce = "altro")
        rejected(jwt(good, pair), now = 3000)
        rejected(jwt(good.replace("auth.openai.com", "falso.example"), pair))
        val parts = jwt(good, pair).split(".")
        rejected("${parts[0]}.${enc(good.replace("\"u\"", "\"x\"").toByteArray())}.${parts[2]}")
    }

    private fun enc(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    private fun jwt(claims: String, pair: KeyPair): String {
        val head = enc("""{"alg":"RS256","kid":"k"}""".toByteArray()) + "." + enc(claims.toByteArray())
        val sig = Signature.getInstance("SHA256withRSA")
            .run { initSign(pair.private); update(head.toByteArray()); sign() }
        return "$head.${enc(sig)}"
    }

    private fun jwks(pair: KeyPair): String {
        val k = pair.public as RSAPublicKey
        return """{"keys":[{"kid":"k","n":"${enc(k.modulus.toByteArray())}","e":"${enc(k.publicExponent.toByteArray())}"}]}"""
    }
}
