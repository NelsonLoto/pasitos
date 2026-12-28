package com.pasitos.backend

import com.pasitos.backend.account.AccountsTable as A
import com.pasitos.backend.account.ConsentsTable
import com.pasitos.backend.auth.*
import com.pasitos.backend.common.*
import com.pasitos.backend.common.DatabaseConfig
import com.pasitos.backend.mail.*
import com.pasitos.backend.web.configureAccountWeb
import com.pasitos.shared.api.*
import com.pasitos.shared.api.auth.*
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.*
import org.testcontainers.postgresql.PostgreSQLContainer
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse as JavaResponse
import java.time.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

@Testcontainers
class EmailIntegrationTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer("postgres:16-alpine")
        @Container @JvmStatic val mailpit = GenericContainer("axllent/mailpit:v1.34.0")
            .withExposedPorts(1025, 8025).waitingFor(Wait.forHttp("/readyz").forPort(8025))
        private lateinit var factory: DatabaseFactory
        private lateinit var smtp: SmtpAccountMail
        private val passwords = PasswordHasher()
        private val http = java.net.http.HttpClient.newHttpClient()
        private val json = Json { ignoreUnknownKeys = true }
        @BeforeAll @JvmStatic fun setup() {
            factory = DatabaseFactory(DatabaseConfig(postgres.host, postgres.firstMappedPort, postgres.databaseName, postgres.username, postgres.password))
            smtp = SmtpAccountMail(MailConfig(mailpit.host, mailpit.getMappedPort(1025), null, null,
                "sender@example.test", "https://api.example.test", false))
        }
        @AfterAll @JvmStatic fun close() { smtp.close(); factory.close() }
        private fun mailApi(path: String, method: String = "GET"): String {
            val request = HttpRequest.newBuilder(URI("http://${mailpit.host}:${mailpit.getMappedPort(8025)}$path"))
                .method(method, HttpRequest.BodyPublishers.noBody()).build()
            val response = http.send(request, JavaResponse.BodyHandlers.ofString())
            check(response.statusCode() in 200..299)
            return response.body()
        }
        private fun messages(): JsonArray = json.parseToJsonElement(mailApi("/api/v1/messages")).jsonObject.getValue("messages").jsonArray
        private fun message(): JsonObject {
            val id = messages().first().jsonObject.getValue("ID").jsonPrimitive.content
            return json.parseToJsonElement(mailApi("/api/v1/message/$id")).jsonObject
        }
        private fun token(): String {
            val body = message().getValue("Text").jsonPrimitive.content
            return Regex("token=([A-Za-z0-9_-]{43})").find(body)!!.groupValues[1]
        }
    }

    private val now = AtomicReference(Instant.parse("2026-11-29T12:00:00Z"))
    private val clock = object : Clock() {
        override fun instant(): Instant = now.get()
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }
    private lateinit var links: EmailLinkService
    private lateinit var auth: AuthService
    private val config = AuthConfig("synthetic-signing-key-only-".repeat(4), requestsPerMinute = 500)
    private fun registration() = RegisterRequest("Prueba", "Sintética", "  USER@EXAMPLE.TEST  ", "Prueba12345", true)

    @BeforeEach fun reset() {
        transaction(factory.database) { exec("TRUNCATE accounts CASCADE") }
        mailApi("/api/v1/messages", "DELETE")
        links = EmailLinkService(factory.database, smtp, "https://api.example.test", clock, passwords)
        auth = AuthService(factory.database, config, AuthTokens(config, clock), passwords, clock, links)
    }

    @Test fun `RF-CTA-01 registro envia SMTP HTML y texto y guarda solo hash y consentimiento`() {
        val session = auth.register(registration())
        assertFalse(session.account.emailVerified)
        val mail = message()
        assertTrue(mail.getValue("Text").jsonPrimitive.content.contains("24 horas"))
        assertTrue(mail.getValue("HTML").jsonPrimitive.content.contains("https://api.example.test/web/verify-email?token="))
        assertTrue(mail.getValue("To").jsonArray.single().jsonObject.getValue("Address").jsonPrimitive.content == "user@example.test")
        val raw = token()
        transaction(factory.database) {
            val saved = EmailTokensTable.selectAll().single()
            assertEquals(32, saved[EmailTokensTable.tokenHash].size)
            assertContentEquals(java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()), saved[EmailTokensTable.tokenHash])
            assertFalse(saved.toString().contains(raw))
            assertEquals(clock.instant().plus(Duration.ofHours(24)), saved[EmailTokensTable.expiresAt])
            assertEquals("1", ConsentsTable.selectAll().single()[ConsentsTable.version])
            assertEquals(clock.instant(), ConsentsTable.selectAll().single()[ConsentsTable.acceptedAt])
        }
        assertEquals(ErrorCode.EMAIL_NOT_VERIFIED, assertFailsWith<AuthFailure> { auth.login(LoginRequest("user@example.test", "Prueba12345")) }.code)
        links.verify(raw)
        assertTrue(auth.me(Caller(UUID.fromString(session.account.id), UUID.randomUUID())).emailVerified)
        assertNotNull(auth.login(LoginRequest("user@example.test", "Prueba12345")))
        assertFailsWith<InvalidEmailLink> { links.verify(raw) }
    }

    @Test fun `RF-CTA-01 CA2 a CA4 invalidos no crean cuenta ni envian y duplicado no reenvia`() {
        for (request in listOf(registration().copy(password = "abcdefgh"), registration().copy(password = "12345678"),
            registration().copy(password = "a1"), registration().copy(acceptTerms = false), registration().copy(termsVersion = "old"))) {
            assertFailsWith<AuthFailure> { auth.register(request) }
        }
        assertEquals(0, messages().size)
        transaction(factory.database) { assertEquals(0L, A.selectAll().count()) }
        auth.register(registration())
        assertEquals(ErrorCode.EMAIL_ALREADY_IN_USE, assertFailsWith<AuthFailure> { auth.register(registration()) }.code)
        assertEquals(1, messages().size)
    }

    @Test fun `RN-CTA-06 verificacion vence exactamente a las 24 horas y el reenvio permite continuar`() {
        auth.register(registration()); val old = token()
        now.set(now.get().plus(Duration.ofHours(24)))
        assertFailsWith<InvalidEmailLink> { links.verify(old) }
        val known = links.request("USER@example.test", true)
        val current = token()
        assertNotEquals(old, current)
        assertEquals(known, links.request("unknown@example.test", true))
        links.verify(current)
        links.request("user@example.test", true)
        assertEquals(2, messages().size)
    }

    @Test fun `RF-CTA-05 recuperar revoca acceso y refresh de todas las sesiones y no resucita enlaces anteriores`() {
        val first = auth.register(registration()); links.verify(token())
        val second = auth.login(LoginRequest("user@example.test", "Prueba12345"))
        assertEquals(links.request("user@example.test", false), links.request("unknown@example.test", false))
        val firstLink = token()
        links.request("user@example.test", false); val reset = token()
        assertFailsWith<AuthFailure> { links.reset(reset, "weak") }
        links.checkReset(reset)
        links.reset(reset, "Nueva12345")
        for (session in listOf(first, second)) {
            assertFailsWith<AuthFailure> { auth.refresh(RefreshRequest(session.refreshToken)) }
            assertNull(auth.validate(auth.tokens.verifier.verify(session.accessToken)))
        }
        assertEquals(ErrorCode.INVALID_CREDENTIALS, assertFailsWith<AuthFailure> { auth.login(LoginRequest("user@example.test", "Prueba12345")) }.code)
        assertNotNull(auth.login(LoginRequest("user@example.test", "Nueva12345")))
        assertFailsWith<InvalidEmailLink> { links.reset(reset, "Otra12345") }
        assertFailsWith<InvalidEmailLink> { links.reset(firstLink, "Otra12345") }
    }

    @Test fun `RN-CTA-06 recuperar vence a los 60 minutos y no mezcla propositos`() {
        auth.register(registration()); val verification = token()
        assertFailsWith<InvalidEmailLink> { links.reset(verification, "Nueva12345") }
        links.request("user@example.test", false); val reset = token()
        assertFailsWith<InvalidEmailLink> { links.verify(reset) }
        now.set(now.get().plus(Duration.ofMinutes(60)))
        assertFailsWith<InvalidEmailLink> { links.checkReset(reset) }
        assertFailsWith<InvalidEmailLink> { links.reset(reset, "Nueva12345") }
        for (bad in listOf("", "bad", "x".repeat(43))) assertFailsWith<InvalidEmailLink> { links.verify(bad) }
    }

    @Test fun `RF-CTA-05 recuperar sin contraseña funciona aun con login bloqueado`() {
        val session = auth.register(registration()); links.verify(token())
        transaction(factory.database) { A.update({ A.id eq UUID.fromString(session.account.id) }) {
            it[passwordHash] = null; it[failedLoginCount] = 5; it[lockedUntil] = clock.instant().plusSeconds(900)
        } }
        links.request("user@example.test", false); links.reset(token(), "Nueva12345")
        transaction(factory.database) { assertTrue(passwords.matches("Nueva12345", A.selectAll().single()[A.passwordHash])) }
        // El bloqueo de login conserva su vencimiento; no impide recuperar.
        now.set(now.get().plusSeconds(901))
        assertNotNull(auth.login(LoginRequest("user@example.test", "Nueva12345")))
    }

    @Test fun `RN-CTA-06 consumo concurrente de un enlace solo permite un cambio`() = runBlocking {
        auth.register(registration()); links.request("user@example.test", false); val raw = token()
        val results = (1..2).map { async(Dispatchers.IO) {
            try { links.reset(raw, "Nueva12345"); true } catch (_: InvalidEmailLink) { false }
        } }.awaitAll()
        assertEquals(1, results.count { it })
    }

    @Test fun `RF-CTA-05 fallo SMTP no revela si existe una cuenta`() {
        auth.register(registration())
        val unavailable = EmailLinkService(factory.database, AccountMail { _, _, _ -> error("synthetic transport failure") },
            "https://example.test", clock, passwords)
        assertEquals(unavailable.request("user@example.test", false), unavailable.request("unknown@example.test", false))
    }

    @Test fun `ADR-27 paginas publicas verifican muestran errores y permiten pedir otro enlace`() = testApplication {
        application {
            configureHttp(factory::isHealthy); configureAuth(auth, config, links); configureAccountWeb(links)
        }
        val registered = client.post("/api/v1/auth/register") {
            contentType(ContentType.Application.Json); setBody(Json.encodeToString(registration()))
        }
        assertEquals(HttpStatusCode.Created, registered.status)
        val verification = token()
        val verified = client.get("/web/verify-email?token=$verification")
        assertEquals(HttpStatusCode.OK, verified.status)
        assertTrue(verified.bodyAsText().contains("Tu email quedó verificado"))
        assertEquals("no-store", verified.headers[HttpHeaders.CacheControl])
        assertEquals("no-referrer", verified.headers["Referrer-Policy"])
        val used = client.get("/web/verify-email?token=$verification")
        assertEquals(HttpStatusCode.BadRequest, used.status)
        assertTrue(used.bodyAsText().contains("/web/email-verification"))
        val known = client.post("/api/v1/auth/password-reset") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(EmailRequest("user@example.test"))) }
        val unknown = client.post("/api/v1/auth/password-reset") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(EmailRequest("unknown@example.test"))) }
        assertEquals(known.status, unknown.status); assertEquals(known.bodyAsText(), unknown.bodyAsText())
        val reset = token()
        val form = client.get("/web/reset-password?token=$reset")
        assertEquals(HttpStatusCode.OK, form.status); assertTrue(form.bodyAsText().contains("name=\"password\""))
        suspend fun HttpClient.submit(password: String) = post("/web/reset-password") {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(listOf("token" to reset, "password" to password).formUrlEncode())
        }
        assertEquals(HttpStatusCode.BadRequest, client.submit("weak").status)
        val success = client.submit("Nueva12345")
        assertEquals(HttpStatusCode.OK, success.status); assertFalse(success.bodyAsText().contains("Nueva12345"))
        assertEquals(HttpStatusCode.BadRequest, client.get("/web/reset-password?token=$reset").status)
        val retry = client.post("/web/password-reset") { contentType(ContentType.Application.FormUrlEncoded); setBody("email=user%40example.test") }
        assertEquals(HttpStatusCode.OK, retry.status)
    }
}
