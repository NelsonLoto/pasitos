package com.pasitos.backend.auth.google

import com.auth0.jwk.*
import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import com.pasitos.backend.auth.AuthFailure
import com.pasitos.shared.api.ErrorCode
import java.net.URI
import java.net.URL
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.util.Locale
import java.util.concurrent.TimeUnit

internal fun invalidGoogleToken() = AuthFailure(ErrorCode.INVALID_GOOGLE_TOKEN, "No se pudo validar el inicio de sesión con Google")
internal fun googleUnavailable() = AuthFailure(ErrorCode.GOOGLE_UNAVAILABLE, "Google no está disponible. Volvé a intentar en un momento")

fun interface GoogleKeySource { fun get(keyId: String): RSAPublicKey }

/** URL fija: nunca se usan jku/x5u ni otra dirección proporcionada por el token. */
class GooglePublicKeys(private val provider: JwkProvider = googleJwkProvider(URI(KEYS_URL).toURL())) : GoogleKeySource {
    override fun get(keyId: String): RSAPublicKey = try {
        val jwk = provider.get(keyId)
        if (jwk.type != "RSA" || (jwk.algorithm != null && jwk.algorithm != "RS256") ||
            (jwk.usage != null && jwk.usage != "sig")) throw invalidGoogleToken()
        jwk.publicKey as? RSAPublicKey ?: throw invalidGoogleToken()
    } catch (failure: NetworkException) {
        if (failure.cause is GoogleKeyRateExceeded) throw invalidGoogleToken()
        throw googleUnavailable()
    } catch (_: SigningKeyNotFoundException) {
        throw invalidGoogleToken()
    } catch (_: RateLimitReachedException) {
        throw invalidGoogleToken()
    } catch (_: JwkException) {
        throw googleUnavailable()
    }
    companion object { const val KEYS_URL = "https://www.googleapis.com/oauth2/v3/certs" }
}

/** El parámetro de URL permite probar JWKS en un servidor local, sin tráfico hacia Google. */
internal fun googleJwkProvider(url: URL, http: JwksHttpClient? = null): JwkProvider = JwkProviderBuilder(url)
    .cached(10, 1, TimeUnit.DAYS).rateLimited(10, 1, TimeUnit.MINUTES).timeouts(3_000, 3_000)
    .httpClient(LimitedGoogleJwksHttpClient(http ?: GoogleJwksTransport())).build()

data class GoogleIdentity(val subject: String, val email: String) {
    override fun toString() = "GoogleIdentity([redacted])"
}

class GoogleTokenVerifier(private val config: GoogleAuthConfig, private val keys: GoogleKeySource, private val clock: Clock) {
    fun verify(idToken: String): GoogleIdentity = try {
        val decoded = JWT.decode(idToken)
        // Rechazar antes de buscar claves lo que no podría ser un ID token para este backend.
        if (decoded.algorithm != "RS256" || decoded.keyId.isNullOrBlank() ||
            decoded.issuer !in ISSUERS || decoded.audience != listOf(config.clientId) ||
            decoded.expiresAtAsInstant == null || decoded.getClaim("email_verified").asBoolean() != true ||
            decoded.subject.isNullOrBlank()) throw invalidGoogleToken()
        val algorithm = Algorithm.RSA256(keys.get(decoded.keyId), null)
        val verified = (JWT.require(algorithm).withIssuer(*ISSUERS.toTypedArray())
            .withAudience(config.clientId).withClaimPresence("exp").withClaimPresence("sub")
            .withClaim("email_verified", true).acceptLeeway(60) as JWTVerifier.BaseVerification).build(clock).verify(idToken)
        val email = verified.getClaim("email").asString()?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { it.matches(Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) } ?: throw invalidGoogleToken()
        GoogleIdentity(verified.subject, email)
    } catch (_: JWTVerificationException) { throw invalidGoogleToken() }

    companion object { private val ISSUERS = setOf("https://accounts.google.com", "accounts.google.com") }
}
