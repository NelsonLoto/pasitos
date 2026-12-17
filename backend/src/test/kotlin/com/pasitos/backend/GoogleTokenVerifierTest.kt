package com.pasitos.backend

import com.auth0.jwk.*
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.pasitos.backend.auth.AuthFailure
import com.pasitos.backend.auth.google.*
import com.pasitos.shared.api.ErrorCode
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.URI
import java.time.Clock
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class GoogleTokenVerifierTest {
    private val clock = Clock.fixed(TestGoogle.now, ZoneOffset.UTC)
    private val verifier = TestGoogle.verifier(clock)
    private fun invalid(token: String) = assertEquals(ErrorCode.INVALID_GOOGLE_TOKEN, assertFailsWith<AuthFailure> { verifier.verify(token) }.code)

    @Test fun `I1-B2 firma y claims validos con los dos emisores y margen de 60 segundos`() {
        assertEquals("synthetic@example.test", verifier.verify(TestGoogle.token(email = " SYNTHETIC@EXAMPLE.TEST ")).email)
        assertEquals("google-subject-1", verifier.verify(TestGoogle.token { withIssuer("accounts.google.com") }).subject)
        assertNotNull(verifier.verify(TestGoogle.token { withExpiresAt(TestGoogle.now.minusSeconds(59)) }))
        invalid(TestGoogle.token { withExpiresAt(TestGoogle.now.minusSeconds(61)) })
    }

    @Test fun `I1-B2 rechaza firma algoritmo issuer audience y ausencia de claims obligatorios`() {
        invalid(TestGoogle.token(key = TestGoogle.second))
        invalid(TestGoogle.token { withIssuer("https://attacker.example.test") })
        invalid(TestGoogle.token { withAudience("wrong-client") })
        invalid(TestGoogle.token { withAudience(TestGoogle.CLIENT, "another-client") })
        invalid(TestGoogle.token { withExpiresAt(null as java.time.Instant?) })
        invalid(TestGoogle.token(subject = ""))
        invalid(TestGoogle.token(email = "not-an-email"))
        invalid(TestGoogle.token { withClaim("email_verified", false) })
        invalid(TestGoogle.token { withClaim("email_verified", "true") })
        invalid(TestGoogle.token(kid = "missing"))
        invalid(JWT.create().withKeyId("key-1").sign(Algorithm.HMAC256("synthetic-secret")))
        for (value in listOf("", "not-a-token", "a.b.c")) invalid(value)
    }

    @Test fun `I1-B2 no consulta claves para claims invalidos ni confia en URLs del token`() {
        val calls = AtomicInteger()
        val checked = GoogleTokenVerifier(GoogleAuthConfig(TestGoogle.CLIENT), GoogleKeySource { calls.incrementAndGet(); TestGoogle.first.public as java.security.interfaces.RSAPublicKey }, clock)
        assertFailsWith<AuthFailure> { checked.verify(TestGoogle.token { withAudience("wrong") }) }
        assertEquals(0, calls.get())
        checked.verify(TestGoogle.token { withHeader(mapOf("jku" to "https://attacker.example.test/keys")) })
        assertEquals(1, calls.get())
    }

    @Test fun `I1-B2 errores de red se traducen sin incluir su contenido`() {
        val unavailable = GoogleTokenVerifier(GoogleAuthConfig(TestGoogle.CLIENT), GooglePublicKeys(JwkProvider {
            throw NetworkException("synthetic private detail", IOException("synthetic transport"))
        }), clock)
        val failure = assertFailsWith<AuthFailure> { unavailable.verify(TestGoogle.token()) }
        assertEquals(ErrorCode.GOOGLE_UNAVAILABLE, failure.code)
        assertFalse(failure.message.contains("private"))
    }

    @Test fun `I1-B2 cachea claves y obtiene la clave rotada sin trafico de red`() {
        val calls = AtomicInteger()
        val current = java.util.concurrent.atomic.AtomicReference(TestGoogle.jwk())
        val provider = googleJwkProvider(URI(GooglePublicKeys.KEYS_URL).toURL(), JwksHttpClient {
            calls.incrementAndGet()
            JwksHttpResponse(buildJsonObject { put("keys", buildJsonArray { add(current.get()) }) }.toString())
        })
        val keys = GooglePublicKeys(provider)
        assertEquals(TestGoogle.first.public, keys.get("key-1"))
        assertEquals(TestGoogle.first.public, keys.get("key-1"))
        assertEquals(1, calls.get())
        current.set(TestGoogle.jwk(TestGoogle.second, "key-2"))
        assertEquals(TestGoogle.second.public, keys.get("key-2"))
        assertEquals(2, calls.get())
        assertEquals(TestGoogle.first.public, keys.get("key-1"))
        assertEquals(2, calls.get())
    }

    @Test fun `I1-B2 los kid inventados no hacen mas de diez pedidos por minuto`() {
        val calls = AtomicInteger()
        val provider = googleJwkProvider(URI(GooglePublicKeys.KEYS_URL).toURL(), JwksHttpClient {
            calls.incrementAndGet()
            JwksHttpResponse(buildJsonObject { put("keys", buildJsonArray { add(TestGoogle.jwk()) }) }.toString())
        })
        val keys = GooglePublicKeys(provider)
        repeat(11) { assertEquals(ErrorCode.INVALID_GOOGLE_TOKEN, assertFailsWith<AuthFailure> { keys.get("unknown-$it") }.code) }
        assertTrue(calls.get() <= 10)
    }

    @Test fun `I1-B2 el presupuesto de descargas se recupera al terminar la ventana`() {
        val time = java.util.concurrent.atomic.AtomicLong(0)
        val calls = AtomicInteger()
        val http = LimitedGoogleJwksHttpClient(JwksHttpClient { calls.incrementAndGet(); JwksHttpResponse("{}") }, time::get)
        val url = URI(GooglePublicKeys.KEYS_URL).toURL()
        repeat(10) { http.fetch(url) }
        assertFailsWith<GoogleKeyRateExceeded> { http.fetch(url) }
        assertEquals(10, calls.get())
        time.set(java.util.concurrent.TimeUnit.MINUTES.toNanos(1))
        http.fetch(url)
        assertEquals(11, calls.get())
    }
}
