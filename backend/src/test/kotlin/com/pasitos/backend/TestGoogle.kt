package com.pasitos.backend

import com.auth0.jwk.*
import com.auth0.jwt.JWT
import com.auth0.jwt.JWTCreator
import com.auth0.jwt.algorithms.Algorithm
import com.pasitos.backend.auth.google.*
import kotlinx.serialization.json.*
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.util.Base64

/** Credenciales y claves sintéticas: ninguna prueba obtiene tokens o claves de Google. */
internal object TestGoogle {
    const val CLIENT = "synthetic-web-client.apps.googleusercontent.com"
    val now: Instant = Instant.parse("2026-12-17T12:00:00Z")
    val first: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val second: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private fun unsigned(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.dropWhile { it == 0.toByte() }.toByteArray())
    fun jwk(key: KeyPair = first, kid: String = "key-1") = buildJsonObject {
        val public = key.public as RSAPublicKey
        put("kid", kid); put("kty", "RSA"); put("alg", "RS256"); put("use", "sig")
        put("n", unsigned(public.modulus.toByteArray())); put("e", unsigned(public.publicExponent.toByteArray()))
    }
    fun jwkObject(key: KeyPair = first, kid: String = "key-1"): Jwk = Jwk.fromValues(jwk(key, kid).mapValues { it.value.jsonPrimitive.content })
    fun verifier(clock: Clock): GoogleTokenVerifier = GoogleTokenVerifier(GoogleAuthConfig(CLIENT), GooglePublicKeys(JwkProvider { kid ->
        when (kid) {
            "key-1" -> jwkObject()
            "key-2" -> jwkObject(second, "key-2")
            else -> throw SigningKeyNotFoundException("synthetic unknown key", null)
        }
    }), clock)
    fun token(subject: String = "google-subject-1", email: String = "synthetic@example.test", key: KeyPair = first,
        kid: String = "key-1", change: JWTCreator.Builder.() -> Unit = {}): String = JWT.create()
        .withKeyId(kid).withIssuer("https://accounts.google.com").withAudience(CLIENT).withSubject(subject)
        .withIssuedAt(now).withExpiresAt(now.plusSeconds(300)).withClaim("email", email).withClaim("email_verified", true)
        .apply(change).sign(Algorithm.RSA256(key.public as RSAPublicKey, key.private as RSAPrivateKey))
}
