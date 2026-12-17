package com.pasitos.backend

import com.auth0.jwt.JWT
import com.pasitos.backend.account.AccountsTable as A
import com.pasitos.backend.account.ConsentsTable as C
import com.pasitos.backend.auth.*
import com.pasitos.backend.auth.google.*
import com.pasitos.backend.common.*
import com.pasitos.backend.common.DatabaseConfig
import com.pasitos.shared.api.*
import com.pasitos.shared.api.auth.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.install
import io.ktor.server.plugins.ratelimit.*
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.*
import org.testcontainers.postgresql.PostgreSQLContainer
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes

@Testcontainers
class GoogleAuthIntegrationTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer("postgres:16-alpine")
        private lateinit var factory: DatabaseFactory
        private lateinit var hash: String
        @BeforeAll @JvmStatic fun setup() {
            factory = DatabaseFactory(DatabaseConfig(postgres.host, postgres.firstMappedPort, postgres.databaseName, postgres.username, postgres.password))
            hash = PasswordHasher().hash("Synthetic12345")
        }
        @AfterAll @JvmStatic fun close() = factory.close()
    }
    private val clock = Clock.fixed(TestGoogle.now, ZoneOffset.UTC)
    private val config = AuthConfig("synthetic-only-signing-key-".repeat(4), "synthetic-terms-v2", 500)
    private val tokens = AuthTokens(config, clock)
    private val json = Json { ignoreUnknownKeys = true }
    private fun service(verifier: GoogleTokenVerifier = TestGoogle.verifier(clock)) = GoogleAuthService(factory.database, config, tokens, verifier, clock)
    private fun request(subject: String = "google-subject-1", email: String = "synthetic@example.test", accepted: Boolean = true) =
        GoogleAuthRequest(TestGoogle.token(subject, email), accepted, " Nombre confirmado ", " Apellido confirmado ", "Dispositivo de prueba")

    @BeforeEach fun reset() { transaction(factory.database) { exec("TRUNCATE accounts CASCADE") } }

    private fun account(email: String = "synthetic@example.test", verified: Boolean = true, subject: String? = null): UUID = transaction(factory.database) {
        UUID.randomUUID().also { id ->
            A.insert {
                it[A.id] = id; it[A.email] = email; it[firstName] = "Existente"; it[lastName] = "Sintético"
                it[emailVerifiedAt] = if (verified) clock.instant() else null; it[googleSubject] = subject
                it[passwordHash] = hash; it[isGuardian] = true; it[lastMode] = "GUARDIAN"
            }
            C.insert {
                it[C.id] = UUID.randomUUID(); it[accountId] = id; it[type] = "TERMS"
                it[version] = config.termsVersion; it[acceptedAt] = clock.instant()
            }
        }
    }
    private fun oldSession(accountId: UUID): UUID = transaction(factory.database) {
        UUID.randomUUID().also { AuthRepository().insertSession(it, accountId, tokens.hash(UUID.randomUUID().toString()), "old", clock.instant()) }
    }

    @Test fun `RF-CTA-03 primer ingreso sin terminos no persiste cuenta consentimiento ni sesion`() {
        val failure = assertFailsWith<AuthFailure> { service().login(request(accepted = false)) }
        assertEquals(ErrorCode.TERMS_REQUIRED, failure.code)
        transaction(factory.database) {
            assertEquals(0L, A.selectAll().count()); assertEquals(0L, C.selectAll().count()); assertEquals(0L, SessionsTable.selectAll().count())
        }
    }

    @Test fun `RF-CTA-03 primer ingreso confirma nombres y crea tutor verificado sin password`() {
        val response = service().login(request(email = " SYNTHETIC@EXAMPLE.TEST "))
        assertEquals("synthetic@example.test", response.account.email)
        assertEquals("Nombre confirmado", response.account.firstName); assertEquals("Apellido confirmado", response.account.lastName)
        assertTrue(response.account.emailVerified); assertFalse(response.account.hasPassword); assertTrue(response.account.isGuardian)
        assertEquals(AccountMode.GUARDIAN, response.account.lastMode); assertFalse(response.account.termsPending)
        transaction(factory.database) {
            val row = A.selectAll().single(); assertEquals("google-subject-1", row[A.googleSubject]); assertNull(row[A.passwordHash])
            assertEquals(config.termsVersion, C.selectAll().single()[C.version]); assertEquals(clock.instant(), C.selectAll().single()[C.acceptedAt])
            val session = SessionsTable.selectAll().single()
            assertContentEquals(tokens.hash(response.refreshToken), session[SessionsTable.refreshTokenHash])
            assertEquals(clock.instant().plus(AuthTokens.SESSION_LIFETIME), session[SessionsTable.expiresAt])
        }
        val access = tokens.verifier.verify(response.accessToken)
        assertEquals(response.account.id, access.subject)
        assertEquals(clock.instant().plus(AuthTokens.ACCESS_LIFETIME), access.expiresAtAsInstant)
        assertFalse(response.toString().contains(response.accessToken))
    }

    @Test fun `RF-CTA-03 nombres faltantes responden por campo sin guardar nada`() {
        val failure = assertFailsWith<AuthFailure> { service().login(request().copy(firstName = " ", lastName = null)) }
        assertEquals(ErrorCode.INVALID_INPUT, failure.code)
        assertEquals(setOf("firstName", "lastName"), failure.fields!!.keys)
        transaction(factory.database) { assertEquals(0L, A.selectAll().count()); assertEquals(0L, SessionsTable.selectAll().count()) }
    }

    @Test fun `RN-CTA-04 asocia cuenta verificada conserva password sesiones y datos previos`() {
        val id = account(); val prior = oldSession(id)
        val response = service().login(request(accepted = false))
        assertEquals(id.toString(), response.account.id); assertTrue(response.account.hasPassword)
        assertEquals("Existente", response.account.firstName)
        transaction(factory.database) {
            assertEquals(1L, A.selectAll().count()); assertEquals(1L, C.selectAll().count())
            val row = A.selectAll().single(); assertEquals(hash, row[A.passwordHash]); assertEquals("google-subject-1", row[A.googleSubject])
            assertEquals(2L, SessionsTable.selectAll().count()); assertTrue(SessionsTable.selectAll().where { SessionsTable.id eq prior }.any())
        }
    }

    @Test fun `RN-CTA-04 cuenta sin verificar pierde password y todas sus sesiones anteriores`() {
        val id = account(verified = false); val first = oldSession(id); val second = oldSession(id)
        val response = service().login(request(accepted = false))
        assertEquals(id.toString(), response.account.id); assertTrue(response.account.emailVerified); assertFalse(response.account.hasPassword)
        transaction(factory.database) {
            val row = A.selectAll().single(); assertNull(row[A.passwordHash]); assertNotNull(row[A.emailVerifiedAt])
            assertEquals("google-subject-1", row[A.googleSubject]); assertEquals(1L, SessionsTable.selectAll().count())
            assertFalse(SessionsTable.selectAll().where { SessionsTable.id inList listOf(first, second) }.any())
        }
    }

    @Test fun `RN-CTA-04 subject estable tiene prioridad sobre un email cambiado en Google`() {
        val id = account(email = "original@example.test", subject = "stable-google-subject")
        val other = account(email = "new@example.test", subject = "another-google-subject")
        val response = service().login(request("stable-google-subject", "new@example.test", accepted = false))
        assertEquals(id.toString(), response.account.id); assertEquals("original@example.test", response.account.email)
        transaction(factory.database) {
            assertEquals(2L, A.selectAll().count())
            assertEquals("another-google-subject", A.selectAll().where { A.id eq other }.single()[A.googleSubject])
        }
    }

    @Test fun `RN-CTA-04 no asocia el mismo email a otro subject de Google`() {
        account(subject = "already-associated")
        val failure = assertFailsWith<AuthFailure> { service().login(request(subject = "another-subject")) }
        assertEquals(ErrorCode.EMAIL_ALREADY_IN_USE, failure.code)
        transaction(factory.database) {
            assertEquals("already-associated", A.selectAll().single()[A.googleSubject]); assertEquals(0L, SessionsTable.selectAll().count())
        }
    }

    @Test fun `RN-CTA-05 bloqueo por password no bloquea Google ni cambia sus contadores`() {
        val id = account()
        transaction(factory.database) { A.update({ A.id eq id }) { it[failedLoginCount] = 5; it[lockedUntil] = clock.instant().plusSeconds(900) } }
        assertEquals(id.toString(), service().login(request(accepted = false)).account.id)
        transaction(factory.database) { assertEquals(5, A.selectAll().single()[A.failedLoginCount]); assertNotNull(A.selectAll().single()[A.lockedUntil]) }
    }

    @Test fun `I1-B2 token invalido o Google no disponible no cambian la base`() {
        assertEquals(ErrorCode.INVALID_GOOGLE_TOKEN, assertFailsWith<AuthFailure> { service().login(request().copy(idToken = "bad")) }.code)
        val unavailable = GoogleTokenVerifier(GoogleAuthConfig(TestGoogle.CLIENT), GoogleKeySource { throw googleUnavailable() }, clock)
        assertEquals(ErrorCode.GOOGLE_UNAVAILABLE, assertFailsWith<AuthFailure> { service(unavailable).login(request()) }.code)
        transaction(factory.database) { assertEquals(0L, A.selectAll().count()); assertEquals(0L, C.selectAll().count()); assertEquals(0L, SessionsTable.selectAll().count()) }
    }

    @Test fun `I1-B2 dos primeros ingresos simultaneos crean una sola cuenta y consentimiento`() = runBlocking {
        val service = service()
        val responses = (1..2).map { async(Dispatchers.IO) { service.login(request()) } }.awaitAll()
        assertEquals(1, responses.map { it.account.id }.distinct().size)
        transaction(factory.database) { assertEquals(1L, A.selectAll().count()); assertEquals(1L, C.selectAll().count()); assertEquals(2L, SessionsTable.selectAll().count()) }
    }

    @Test fun `I1-B2 dos subjects simultaneos no comparten la misma cuenta por email`() = runBlocking {
        account(verified = false)
        val service = service()
        val results = listOf("first-subject", "second-subject").map { sub -> async(Dispatchers.IO) {
            try { service.login(request(subject = sub)); null } catch (failure: AuthFailure) { failure.code }
        } }.awaitAll()
        assertEquals(1, results.count { it == null }); assertEquals(1, results.count { it == ErrorCode.EMAIL_ALREADY_IN_USE })
        transaction(factory.database) { assertEquals(1L, A.selectAll().count()); assertEquals(1L, SessionsTable.selectAll().count()) }
    }

    @Test fun `I1-B2 ruta publica devuelve 401 503 409 400 y tokens sin exponer datos en logs`() = testApplication {
        val root = org.slf4j.LoggerFactory.getLogger("com.pasitos.backend.Requests") as ch.qos.logback.classic.Logger
        val captured = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().apply { start() }
        root.addAppender(captured)
        val offline = java.util.concurrent.atomic.AtomicBoolean(false)
        val verifier = GoogleTokenVerifier(GoogleAuthConfig(TestGoogle.CLIENT), GoogleKeySource {
            if (offline.get()) throw googleUnavailable()
            TestGoogle.first.public as RSAPublicKey
        }, clock)
        application {
            configureHttp(factory::isHealthy)
            install(RateLimit) { register(RateLimitName("auth")) { rateLimiter(500, 1.minutes); requestKey { it.request.local.remoteHost } } }
            configureGoogleAuth(service(verifier))
        }
        suspend fun send(request: GoogleAuthRequest) = client.post("/api/v1/auth/google") {
            contentType(ContentType.Application.Json); setBody(Json.encodeToString(request))
        }
        try {
            val invalid = send(request().copy(idToken = "private-invalid-token"))
            assertEquals(HttpStatusCode.Unauthorized, invalid.status)
            assertEquals(ErrorCode.INVALID_GOOGLE_TOKEN, json.decodeFromString<ErrorResponse>(invalid.bodyAsText()).code)
            offline.set(true)
            val unavailable = send(request()); assertEquals(HttpStatusCode.ServiceUnavailable, unavailable.status)
            assertEquals(ErrorCode.GOOGLE_UNAVAILABLE, json.decodeFromString<ErrorResponse>(unavailable.bodyAsText()).code)
            offline.set(false)
            assertEquals(HttpStatusCode.Conflict, send(request(accepted = false)).status)
            assertEquals(HttpStatusCode.BadRequest, send(request().copy(firstName = "")).status)
            val valid = send(request()); assertEquals(HttpStatusCode.OK, valid.status)
            val result = json.decodeFromString<AuthResponse>(valid.bodyAsText()); assertNotNull(tokens.verifier.verify(result.accessToken))
            val logged = captured.list.joinToString("\n") { it.formattedMessage }
            for (secret in listOf("private-invalid-token", request().idToken, "synthetic@example.test", result.accessToken, result.refreshToken)) {
                assertFalse(logged.contains(secret))
            }
        } finally { root.detachAppender(captured); captured.stop() }
    }

    @Test fun `I1-B2 ruta Google comparte el limite de autenticacion`() = testApplication {
        application {
            configureHttp(factory::isHealthy)
            install(RateLimit) { register(RateLimitName("auth")) { rateLimiter(1, 1.minutes); requestKey { it.request.local.remoteHost } } }
            configureGoogleAuth(service())
        }
        repeat(2) { index ->
            val response = client.post("/api/v1/auth/google") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(request())) }
            assertEquals(if (index == 0) HttpStatusCode.OK else HttpStatusCode.TooManyRequests, response.status)
            if (index == 1) assertNotNull(response.headers[HttpHeaders.RetryAfter])
        }
    }
}
