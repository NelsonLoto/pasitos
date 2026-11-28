package com.pasitos.backend

import com.pasitos.backend.account.AccountsTable
import com.pasitos.backend.account.ConsentsTable
import com.pasitos.backend.auth.*
import com.pasitos.backend.child.ChildService
import com.pasitos.backend.child.ChildrenTable
import com.pasitos.backend.child.configureChildren
import com.pasitos.backend.common.DatabaseConfig
import com.pasitos.backend.common.DatabaseFactory
import com.pasitos.backend.guardianship.GuardianshipsTable
import com.pasitos.shared.api.ErrorCode
import com.pasitos.shared.api.ErrorResponse
import com.pasitos.shared.api.auth.AuthResponse
import com.pasitos.shared.api.auth.LoginRequest
import com.pasitos.shared.api.auth.RegisterRequest
import com.pasitos.shared.api.child.*
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** I1-B4 contra PostgreSQL 16 real: alta, lectura y edición de hijos (RF-HIJ-01 a 03). Datos sintéticos. */
@Testcontainers
class ChildIntegrationTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer("postgres:16-alpine")
        private lateinit var factory: DatabaseFactory
        private val passwords = PasswordHasher()
        private val secret = "synthetic-test-signing-key-only-".repeat(3)
        @BeforeAll @JvmStatic fun setup() {
            factory = DatabaseFactory(DatabaseConfig(postgres.host, postgres.firstMappedPort, postgres.databaseName, postgres.username, postgres.password))
        }
        @AfterAll @JvmStatic fun close() = factory.close()
    }

    /** 18/11/2026 09:00 en Argentina. */
    private val clock = FixedClock(Instant.parse("2026-11-18T12:00:00Z"))
    private val json = Json { ignoreUnknownKeys = true }
    private data class Tutor(val id: UUID, val token: String, val email: String)

    @BeforeEach fun reset() = transaction(factory.database) { exec("TRUNCATE accounts, children, access_revocations CASCADE"); Unit }

    private fun Application.app() {
        configureHttp(factory::isHealthy)
        val config = AuthConfig(secret, "1", 500)
        configureAuth(AuthService(factory.database, config, AuthTokens(config, clock), passwords, clock), config)
        configureChildren(ChildService(factory.database, clock))
    }

    private suspend fun HttpClient.tutor(email: String = "${UUID.randomUUID()}@example.test"): Tutor {
        val response = post("/api/v1/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(RegisterRequest("Prueba", "Sintética", email, "Prueba12345", true)))
        }
        val session = json.decodeFromString<AuthResponse>(response.bodyAsText())
        return Tutor(UUID.fromString(session.account.id), session.accessToken, email)
    }

    /** El token de acceso dura 15 minutos: después de mover el reloj hay que volver a iniciar sesión. */
    private suspend fun HttpClient.login(tutor: Tutor): Tutor {
        val response = post("/api/v1/auth/login") {
            contentType(ContentType.Application.Json); setBody(Json.encodeToString(LoginRequest(tutor.email, "Prueba12345")))
        }
        return tutor.copy(token = json.decodeFromString<AuthResponse>(response.bodyAsText()).accessToken)
    }

    private fun creation(id: UUID = UUID.randomUUID(), birthDate: String = "2026-06-15", weeks: Int? = 38) = CreateChildRequest(
        id.toString(), "Luz", "Sintética", Sex.FEMALE, birthDate, weeks, birthWeightKg = 3.25, avatarKey = "rabbit",
        representationDeclared = true,
    )

    private fun edit(birthDate: String = "2026-06-15", allergies: String? = null) =
        UpdateChildRequest("Sol", "Sintética", Sex.MALE, birthDate, 36, birthLengthCm = 48.5, allergies = allergies)

    private suspend fun HttpClient.create(tutor: Tutor, request: CreateChildRequest) = post("/api/v1/children") {
        bearerAuth(tutor.token); contentType(ContentType.Application.Json); setBody(Json.encodeToString(request))
    }

    private suspend fun HttpClient.update(tutor: Tutor, id: String, request: UpdateChildRequest) = patch("/api/v1/children/$id") {
        bearerAuth(tutor.token); contentType(ContentType.Application.Json); setBody(Json.encodeToString(request))
    }

    private suspend fun HttpClient.read(tutor: Tutor, id: String) = get("/api/v1/children/$id") { bearerAuth(tutor.token) }

    private suspend fun HttpResponse.child(): ChildResponse = json.decodeFromString(bodyAsText())
    private suspend fun HttpResponse.error(): ErrorResponse = json.decodeFromString(bodyAsText())

    private suspend fun assertFields(response: HttpResponse, vararg fields: String) {
        assertEquals(HttpStatusCode.BadRequest, response.status, response.bodyAsText())
        assertEquals(fields.toSet(), response.error().fields.orEmpty().keys)
    }

    private suspend fun assertRule(response: HttpResponse, rule: String) {
        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals(ErrorCode.BUSINESS_RULE, response.error().code)
        assertEquals(rule, response.error().rule)
    }

    private fun addSecondary(childId: String, account: UUID) = transaction(factory.database) {
        GuardianshipsTable.insert {
            it[GuardianshipsTable.childId] = UUID.fromString(childId); it[accountId] = account
            it[role] = "SECONDARY"; it[syncVersion] = 0
        }
        Unit
    }

    private fun childCount() = transaction(factory.database) { ChildrenTable.selectAll().count() }

    @Test fun `RF-HIJ-01 CA1 el alta crea el perfil con su tutor principal y la declaracion`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        val request = creation()
        val response = client.create(tutor, request)
        assertEquals(HttpStatusCode.Created, response.status)
        val child = response.child()
        assertEquals(ChildResponse(request.id, "Luz", "Sintética", Sex.FEMALE, "2026-06-15", 38, false, 3.25, null, null,
            null, null, "rabbit", ChildStatus.ACTIVE), child)
        assertEquals(child, client.read(tutor, request.id).child())
        transaction(factory.database) {
            val guardianship = GuardianshipsTable.selectAll().single()
            assertEquals(tutor.id, guardianship[GuardianshipsTable.accountId])
            assertEquals("PRINCIPAL", guardianship[GuardianshipsTable.role])
            val declaration = ConsentsTable.selectAll().where { ConsentsTable.type eq "GUARDIAN_DECLARATION" }.single()
            assertEquals(GUARDIAN_DECLARATION_VERSION, declaration[ConsentsTable.version])
            assertEquals(UUID.fromString(request.id), declaration[ConsentsTable.childId])
            assertEquals(tutor.id, ChildrenTable.selectAll().single()[ChildrenTable.createdByAccountId])
        }
    }

    @Test fun `RF-HIJ-01 CA3 rechaza una fecha futura o de 15 anos o mas en hora argentina`() = testApplication {
        application { app() }
        clock.now = Instant.parse("2026-11-18T02:59:59Z") // Todavía es 17/11 en Argentina.
        val tutor = client.tutor()
        assertRule(client.create(tutor, creation(birthDate = "2026-11-18")), "RN-HIJ-01")
        assertEquals(HttpStatusCode.Created, client.create(tutor, creation(birthDate = "2026-11-17")).status)
        assertRule(client.create(tutor, creation(birthDate = "2011-11-17")), "RN-HIJ-01") // Cumple 15 hoy.
        assertEquals(HttpStatusCode.Created, client.create(tutor, creation(birthDate = "2011-11-18")).status)
        clock.now = Instant.parse("2026-11-18T03:00:00Z")
        assertEquals(HttpStatusCode.Created, client.create(tutor, creation(birthDate = "2026-11-18")).status)
        assertFields(client.create(tutor, creation(birthDate = "2026-02-30")), "birthDate")
        assertEquals(3, childCount())
    }

    @Test fun `RF-HIJ-01 CA4 rechaza medidas al nacer fuera de los rangos de PVM-06`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        assertFields(client.create(tutor, creation().copy(birthWeightKg = 6.6, birthLengthCm = 24.9, birthHeadCircumferenceCm = 42.1)),
            "birthWeightKg", "birthLengthCm", "birthHeadCircumferenceCm")
        val decimals = client.create(tutor, creation().copy(birthWeightKg = 3.1234, birthLengthCm = 50.25))
        assertFields(decimals, "birthWeightKg", "birthLengthCm")
        assertEquals("Usá hasta 3 decimales", decimals.error().fields!!["birthWeightKg"])
        val limits = client.create(tutor, creation().copy(birthWeightKg = 0.3, birthLengthCm = 62.0, birthHeadCircumferenceCm = 18.0))
        assertEquals(HttpStatusCode.Created, limits.status)
        assertEquals(Triple(0.3, 62.0, 18.0), limits.child().let { Triple(it.birthWeightKg, it.birthLengthCm, it.birthHeadCircumferenceCm) })
    }

    @Test fun `RF-HIJ-01 CA5 No lo se se guarda como 40 semanas`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        val unknown = client.create(tutor, creation(weeks = null)).child()
        assertEquals(40 to true, unknown.gestationalWeeks to unknown.gestationalWeeksUnknown)
        val known = client.create(tutor, creation(weeks = 40)).child()
        assertEquals(40 to false, known.gestationalWeeks to known.gestationalWeeksUnknown)
        assertFields(client.create(tutor, creation(weeks = 21)), "gestationalWeeks")
        assertFields(client.create(tutor, creation(weeks = 43)), "gestationalWeeks")
    }

    @Test fun `RF-HIJ-01 exige la declaracion y una cuenta con perfil de tutor`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        assertFields(client.create(tutor, creation().copy(representationDeclared = false)), "representationDeclared")
        transaction(factory.database) { AccountsTable.update({ AccountsTable.id eq tutor.id }) { it[isGuardian] = false } }
        val forbidden = client.create(tutor, creation())
        assertEquals(HttpStatusCode.Forbidden, forbidden.status)
        assertEquals(ErrorCode.FORBIDDEN, forbidden.error().code)
        assertEquals(0, childCount())
    }

    @Test fun `I1-B4 reenviar el alta no duplica al nino y un id ajeno responde 409 sin datos`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        val other = client.tutor()
        val request = creation()
        val first = client.create(tutor, request)
        val retry = client.create(tutor, request)
        assertEquals(HttpStatusCode.OK, retry.status)
        assertEquals(first.child(), retry.child())
        val changed = client.create(tutor, request.copy(firstName = "Otro"))
        assertEquals(HttpStatusCode.Conflict, changed.status)
        assertEquals(ErrorCode.CHILD_ID_IN_USE, changed.error().code)
        val foreign = client.create(other, request)
        assertEquals(changed.bodyAsText(), foreign.bodyAsText())
        assertFalse(foreign.bodyAsText().contains("Luz"))
        assertFields(client.create(tutor, creation().copy(id = "no-es-un-uuid")), "id")
        assertEquals(1, childCount())
    }

    @Test fun `I1-B4 dos altas iguales a la vez crean un solo nino`() {
        val tutor = transaction(factory.database) {
            UUID.randomUUID().also { id ->
                AccountsTable.insert {
                    it[AccountsTable.id] = id; it[email] = "$id@example.test"; it[firstName] = "Prueba"
                    it[lastName] = "Sintética"; it[isGuardian] = true
                }
            }
        }
        val service = ChildService(factory.database, clock)
        val request = creation()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = List(2) { pool.submit<ChildService.Creation> { start.await(); service.create(Caller(tutor, UUID.randomUUID()), request) } }
            start.countDown()
            val created = results.map { it.get(30, TimeUnit.SECONDS).created }
            assertEquals(listOf(false, true), created.sorted())
        } finally { pool.shutdownNow() }
        assertEquals(1, childCount())
    }

    @Test fun `RF-HIJ-01 nombre y apellido se recortan y tienen de 1 a 80 caracteres`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        val trimmed = client.create(tutor, creation().copy(firstName = "  Luz  ", lastName = "\tSintética "))
        assertEquals("Luz" to "Sintética", trimmed.child().let { it.firstName to it.lastName })
        assertFields(client.create(tutor, creation().copy(firstName = "   ")), "firstName")
        assertFields(client.create(tutor, creation().copy(lastName = "a".repeat(81))), "lastName")
        // Se cuentan caracteres, como char_length: 80 emojis entran aunque en UTF-16 sean 160.
        assertEquals(HttpStatusCode.Created, client.create(tutor, creation().copy(firstName = "🙂".repeat(80))).status)
        // Sin estos controles, el carácter nulo llegaría a PostgreSQL y respondería 500.
        assertFields(client.create(tutor, creation().copy(firstName = "Luz\u0000")), "firstName")
        assertFields(client.create(tutor, creation().copy(lastName = "Sin\ntética")), "lastName")
    }

    @Test fun `RN-HIJ-11 solo acepta avatares de la lista`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        assertEquals(null, client.create(tutor, creation().copy(avatarKey = null)).child().avatarKey)
        assertFields(client.create(tutor, creation().copy(avatarKey = "https://example.test/foto.png")), "avatarKey")
    }

    @Test fun `RF-HIJ-02 la edicion reemplaza los campos y los demas tutores ven el cambio`() = testApplication {
        application { app() }
        val principal = client.tutor()
        val secondary = client.tutor()
        val id = creation().id
        client.create(principal, creation(UUID.fromString(id)))
        addSecondary(id, secondary.id)
        val updated = client.update(principal, id, edit())
        assertEquals(HttpStatusCode.OK, updated.status)
        // Lo que no viene queda vacío: el avatar y el peso al nacer se borran.
        assertEquals(ChildResponse(id, "Sol", "Sintética", Sex.MALE, "2026-06-15", 36, false, null, 48.5, null, null, null,
            null, ChildStatus.ACTIVE), updated.child())
        assertEquals(updated.child(), client.read(secondary, id).child()) // CA3
        assertEquals(HttpStatusCode.OK, client.update(secondary, id, edit().copy(firstName = "Luna")).status)
        assertRule(client.update(principal, id, edit(birthDate = "2026-12-01")), "RN-HIJ-01")
    }

    @Test fun `RF-HIJ-02 editar otro dato no vuelve a exigir RN-HIJ-01`() = testApplication {
        application { app() }
        var tutor = client.tutor()
        val id = creation().id
        assertEquals(HttpStatusCode.Created, client.create(tutor, creation(UUID.fromString(id), birthDate = "2011-11-19")).status)
        clock.now = Instant.parse("2026-11-20T12:00:00Z") // Ya cumplió 15 años.
        tutor = client.login(tutor)
        assertEquals(HttpStatusCode.OK, client.update(tutor, id, edit(birthDate = "2011-11-19")).status)
        assertRule(client.update(tutor, id, edit(birthDate = "2011-11-18")), "RN-HIJ-01")
    }

    @Test fun `RF-HIJ-03 alergias y antecedentes tienen hasta 280 caracteres`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        val id = creation().id
        client.create(tutor, creation(UUID.fromString(id)))
        val withNotes = client.update(tutor, id, edit(allergies = "a".repeat(280)).copy(relevantHistory = "Línea 1\nLínea 2"))
        assertEquals("a".repeat(280) to "Línea 1\nLínea 2", withNotes.child().let { it.allergies to it.relevantHistory })
        val tooLong = client.update(tutor, id, edit(allergies = "a".repeat(281)))
        assertFields(tooLong, "allergies")
        assertEquals("Máximo 280 caracteres", tooLong.error().fields!!["allergies"]) // CA2
        assertEquals(null, client.update(tutor, id, edit(allergies = "   ")).child().allergies)
    }

    @Test fun `I1-B4 matriz de permisos sin acceso responde 404 como un nino inexistente`() = testApplication {
        application { app() }
        val tutor = client.tutor()
        val outsider = client.tutor()
        val id = creation().id
        client.create(tutor, creation(UUID.fromString(id)))
        val missing = client.read(outsider, UUID.randomUUID().toString())
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertEquals(ErrorCode.CHILD_NOT_FOUND, missing.error().code)
        for (response in listOf(client.read(outsider, id), client.update(outsider, id, edit()), client.read(outsider, "no-es-un-uuid"))) {
            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals(missing.bodyAsText(), response.bodyAsText())
        }
        assertEquals("Luz", client.read(tutor, id).child().firstName) // La edición ajena no cambió nada.
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/children/$id").status)
    }

    @Test fun `I1-B4 la base rechaza nombres vacios o largos y medidas al nacer no positivas`() = transaction(factory.database) {
        val owner = UUID.randomUUID()
        fun insert(first: String = "Luz", weight: String = "NULL") = "INSERT INTO children (id, first_name, last_name, sex, " +
            "birth_date, gestational_weeks, birth_weight_kg, created_by_account_id, sync_version) VALUES " +
            "(gen_random_uuid(), '$first', 'Prueba', 'FEMALE', '2026-01-10', 40, $weight, '$owner', 0)"
        try {
            exec(insert())
            for (sql in listOf(insert(first = ""), insert(first = " Luz"), insert(first = "a".repeat(81)), insert(weight = "0"))) {
                val savepoint = connection.setSavepoint("expected_rejection")
                val error = assertFailsWith<ExposedSQLException>(sql) { exec(sql) }
                connection.rollback(savepoint)
                assertEquals("23514", error.sqlState)
            }
        } finally { rollback() }
    }

    private class FixedClock(var now: Instant) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }
}
