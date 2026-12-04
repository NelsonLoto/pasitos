package com.pasitos.backend

import com.pasitos.backend.auth.Caller
import com.pasitos.backend.child.ChildService
import com.pasitos.backend.common.DatabaseConfig
import com.pasitos.backend.common.DatabaseFactory
import com.pasitos.backend.measurement.MeasurementRepository
import com.pasitos.backend.measurement.MeasurementsTable
import com.pasitos.backend.sync.SyncService
import com.pasitos.shared.api.AuthorRole
import com.pasitos.shared.api.child.ChildDeletionExpectation
import com.pasitos.shared.api.measurement.*
import com.pasitos.shared.api.sync.*
import kotlinx.serialization.json.*
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** I1-B6 contra PostgreSQL 16 real: mediciones por /sync/push (RF-CRE-01 y RF-CRE-02). Datos sintéticos. */
@Testcontainers
class MeasurementIntegrationTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer("postgres:16-alpine")
        private lateinit var factory: DatabaseFactory
        @BeforeAll @JvmStatic fun setup() {
            factory = DatabaseFactory(DatabaseConfig(postgres.host, postgres.firstMappedPort, postgres.databaseName, postgres.username, postgres.password))
        }
        @AfterAll @JvmStatic fun close() = factory.close()
    }

    /** 04/12/2026 09:00 en Argentina. */
    private val clock = FixedClock(Instant.parse("2026-12-04T12:00:00Z"))
    private val sync = SyncService(factory.database, productionSyncRegistry(clock))

    /** [owner] es el tutor principal de [child] y [partner] el secundario; [outsider] no es su tutor. */
    private lateinit var owner: Caller
    private lateinit var partner: Caller
    private lateinit var outsider: Caller
    private lateinit var child: UUID

    @BeforeEach fun reset() = transaction(factory.database) {
        exec("TRUNCATE accounts, children, access_revocations CASCADE")
        owner = account(); partner = account(); outsider = account()
        child = child(owner, birthDate = "2026-01-10")
        guardian(child, partner, "SECONDARY")
    }

    private fun account(): Caller = UUID.randomUUID().let { id ->
        TransactionManager.current().exec("INSERT INTO accounts (id, email, first_name, last_name, is_guardian) " +
            "VALUES ('$id', '$id@example.test', 'Prueba', 'Sintética', true)")
        Caller(id, UUID.randomUUID())
    }

    private fun child(principal: Caller, birthDate: String): UUID = UUID.randomUUID().also { id ->
        TransactionManager.current().exec("INSERT INTO children (id, first_name, last_name, sex, birth_date, gestational_weeks, " +
            "created_by_account_id) VALUES ('$id', 'Luz', 'Sintética', 'FEMALE', '$birthDate', 40, '${principal.accountId}')")
        guardian(id, principal, "PRINCIPAL")
    }

    private fun guardian(childId: UUID, caller: Caller, role: String) {
        TransactionManager.current().exec("INSERT INTO guardianships (child_id, account_id, role) VALUES ('$childId', '${caller.accountId}', '$role')")
    }

    private fun sql(statement: String) = transaction(factory.database) { exec(statement); Unit }

    private fun data(
        id: UUID = UUID.randomUUID(), target: UUID = child, measuredOn: String = "2026-06-10", weightKg: Double? = 7.25,
        lengthCm: Double? = 65.5, position: LengthPosition? = LengthPosition.LYING, headCm: Double? = 42.0,
    ) = MeasurementData(id.toString(), target.toString(), measuredOn, weightKg, lengthCm, position, headCm)

    private fun upsert(data: MeasurementData) = upsert(Json.encodeToJsonElement(data).jsonObject)
    private fun upsert(data: JsonObject) = SyncMutation(UUID.randomUUID().toString(), MeasurementSync.ENTITY, "UPSERT", data)
    private fun delete(id: String) =
        SyncMutation(UUID.randomUUID().toString(), MeasurementSync.ENTITY, "DELETE", buildJsonObject { put("id", id) })

    private fun push(caller: Caller, mutation: SyncMutation) = sync.push(caller, SyncPushRequest(listOf(mutation))).results.single()

    private fun applied(result: SyncMutationResult): Long? {
        assertEquals(SyncMutationStatus.APPLIED, result.status, "${result.code}: ${result.message}")
        return result.syncVersion
    }

    private fun assertRejected(result: SyncMutationResult, code: String, message: String, rule: String? = null) {
        assertEquals(SyncMutationStatus.REJECTED, result.status)
        assertEquals(Triple(code, message, rule), Triple(result.code, result.message, result.rule))
        assertNull(result.syncVersion)
    }

    private fun rows(caller: Caller = owner, cursor: Long = 0): List<MeasurementRow> =
        sync.changes(caller, cursor).changes[MeasurementSync.COLLECTION].orEmpty().map { Json.decodeFromJsonElement(MeasurementRow.serializer(), it) }

    private fun snapshot(caller: Caller = owner, target: UUID = child): List<MeasurementRow> =
        sync.snapshot(caller, target).changes.getValue(MeasurementSync.COLLECTION).map { Json.decodeFromJsonElement(MeasurementRow.serializer(), it) }

    private fun measurementCount() = transaction(factory.database) { MeasurementsTable.selectAll().count() }

    private fun row(data: MeasurementData, author: Caller = owner, deleted: Boolean = false) = MeasurementRow(
        data.id, data.childId, data.measuredOn, data.weightKg, data.lengthCm, data.lengthPosition, data.headCircumferenceCm,
        data.outlierConfirmed, author.accountId.toString(), AuthorRole.GUARDIAN, deleted,
    )

    @Test fun `RF-CRE-01 CA1 el tutor carga una medicion y la ven todos sus tutores`() {
        val sent = data()
        val version = applied(push(owner, upsert(sent)))
        assertNotNull(version)
        assertEquals(listOf(row(sent)), rows(owner))
        assertEquals(listOf(row(sent)), rows(partner))
        assertEquals(listOf(row(sent)), snapshot(partner))
        assertTrue(rows(outsider).isEmpty())
        transaction(factory.database) {
            val stored = MeasurementsTable.selectAll().single()
            assertEquals(version, stored[MeasurementsTable.syncVersion])
            assertEquals(BigDecimal("7.250"), stored[MeasurementsTable.weightKg]) // Con la escala de la columna.
            assertEquals("GUARDIAN", stored[MeasurementsTable.authorRole])
        }
    }

    @Test fun `14 reenviar la misma medicion conserva la version y no la vuelve a escribir`() {
        val sent = data()
        val version = applied(push(owner, upsert(sent)))
        assertEquals(version, applied(push(owner, upsert(sent))))
        // La app puede reenviar la fila tal como la recibió: el autor y deleted se ignoran.
        val received = sync.changes(owner, 0).changes.getValue(MeasurementSync.COLLECTION).single()
        assertEquals(version, applied(push(owner, upsert(received))))
        assertEquals(1, measurementCount())
        assertEquals(version, transaction(factory.database) { MeasurementsTable.selectAll().single()[MeasurementsTable.syncVersion] })
    }

    @Test fun `ADR-28 el autor es quien envia aunque los datos digan otro`() {
        val sent = data()
        val forged = JsonObject(Json.encodeToJsonElement(sent).jsonObject + mapOf(
            "authorAccountId" to JsonPrimitive(outsider.accountId.toString()), "authorRole" to JsonPrimitive("PEDIATRICIAN"),
        ))
        applied(push(owner, upsert(forged)))
        assertEquals(listOf(row(sent, author = owner)), rows(owner))
    }

    @Test fun `RF-CRE-02 el autor edita su medicion y la version avanza`() {
        val sent = data()
        val first = applied(push(owner, upsert(sent)))!!
        val edited = sent.copy(measuredOn = "2026-06-11", weightKg = 7.3, lengthCm = null, lengthPosition = null)
        val second = applied(push(owner, upsert(edited)))!!
        assertTrue(second > first)
        assertEquals(listOf(row(edited)), rows(partner, cursor = first))
        assertEquals(1, measurementCount())
    }

    @Test fun `RF-CRE-01 el servidor valida con las reglas de shared y la fecha de hoy en Argentina`() {
        clock.now = Instant.parse("2026-12-05T02:00:00Z") // 04/12 23:00 en Argentina; en UTC ya es 05/12.
        assertRejected(push(owner, upsert(data(measuredOn = "2026-12-05"))), "invalid_input", "La fecha no puede ser posterior a hoy")
        applied(push(owner, upsert(data(measuredOn = "2026-12-04"))))
        assertRejected(push(owner, upsert(data(measuredOn = "2026-01-09"))), "invalid_input", "La fecha no puede ser anterior al nacimiento")
        assertRejected(push(owner, upsert(data(measuredOn = "10/06/2026", weightKg = 0.0))), "invalid_input", "Ingresá una fecha válida")
        assertRejected(push(owner, upsert(data(weightKg = null, lengthCm = null, position = null, headCm = null))), "invalid_input",
            "Cargá al menos el peso, la longitud o talla, o el perímetro cefálico")
        val grams = push(owner, upsert(data(weightKg = 7250.0)))
        assertRejected(grams, "invalid_input", "Revisá el peso: tiene que estar entre 0,3 y 200 kg")
        assertFalse(grams.message.orEmpty().contains("7250"))
        assertRejected(push(owner, upsert(data(weightKg = 7.2505))), "invalid_input", "Revisá el peso: usá hasta 3 decimales")
        assertRejected(push(owner, upsert(data(position = null))), "invalid_input", "Indicá si la longitud o talla se midió acostado o de pie")
        assertEquals(1, measurementCount())
    }

    @Test fun `RN-CRE-01 y RN-CRE-03 desde los 5 anos la talla es de pie y sin perimetro cefalico`() {
        val older = transaction(factory.database) { child(owner, birthDate = "2021-12-04") }
        val fifthBirthday = data(target = older, measuredOn = "2026-12-04", lengthCm = 110.0)
        assertRejected(push(owner, upsert(fifthBirthday)), "invalid_input", "Desde los 5 años la talla se mide de pie")
        assertRejected(push(owner, upsert(fifthBirthday.copy(lengthPosition = LengthPosition.STANDING))), "invalid_input",
            "Desde los 5 años no se registra el perímetro cefálico")
        applied(push(owner, upsert(fifthBirthday.copy(lengthPosition = LengthPosition.STANDING, headCircumferenceCm = null))))
        applied(push(owner, upsert(data(target = older, measuredOn = "2026-12-03", lengthCm = 110.0))))
    }

    @Test fun `14 datos ilegibles o ids invalidos se rechazan sin repetir lo enviado`() {
        val id = UUID.randomUUID().toString()
        val unreadable = listOf(
            buildJsonObject { put("id", id); put("childId", child.toString()); put("weightKg", 7.25) },
            buildJsonObject { put("id", id); put("childId", child.toString()); put("measuredOn", "2026-06-10"); put("weightKg", "siete") },
            buildJsonObject { put("id", id); put("childId", child.toString()); put("measuredOn", "2026-06-10"); put("lengthCm", 65.5); put("lengthPosition", "SITTING") },
        )
        for (data in unreadable) {
            val result = push(owner, upsert(data))
            assertRejected(result, "invalid_input", "Los datos de la medición no son válidos")
        }
        assertRejected(push(owner, upsert(data().copy(childId = "no-es-un-uuid"))), "invalid_input", "Los identificadores deben ser UUID válidos")
        assertEquals(0, measurementCount())
    }

    @Test fun `RN-CRE-12 una medicion vigente por autor y fecha`() {
        val first = data()
        applied(push(owner, upsert(first)))
        val sameDay = data(measuredOn = first.measuredOn)
        assertRejected(push(owner, upsert(sameDay)), "business_rule", "Ya cargaste una medición en esa fecha", "RN-CRE-12")
        applied(push(partner, upsert(data(measuredOn = first.measuredOn)))) // Otro autor, la misma fecha.
        applied(push(owner, upsert(first.copy(weightKg = 7.4)))) // Editar la propia no choca consigo misma.
        val nextDay = data(measuredOn = "2026-06-11")
        applied(push(owner, upsert(nextDay)))
        assertRejected(push(owner, upsert(nextDay.copy(measuredOn = first.measuredOn))), "business_rule",
            "Ya cargaste una medición en esa fecha", "RN-CRE-12")
        applied(push(owner, delete(first.id)))
        applied(push(owner, upsert(sameDay))) // La borrada ya no cuenta.
    }

    @Test fun `RN-CRE-12 dos cargas de la misma fecha a la vez guardan una sola`() {
        val executor = Executors.newFixedThreadPool(2)
        try {
            val start = CountDownLatch(1)
            val results = List(2) { executor.submit<SyncMutationResult> { start.await(); push(owner, upsert(data())) } }
            start.countDown()
            val statuses = results.map { it.get(30, TimeUnit.SECONDS) }
            assertEquals(1, statuses.count { it.status == SyncMutationStatus.APPLIED })
            assertEquals(listOf("RN-CRE-12"), statuses.mapNotNull { it.rule })
            assertEquals(1, measurementCount())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun `RF-CRE-02 solo el autor cambia o borra su medicion y sin acceso no se revela que existe`() {
        val sent = data()
        val version = applied(push(owner, upsert(sent)))
        val notAuthor = "Solo quien cargó la medición puede cambiarla"
        assertRejected(push(partner, upsert(sent.copy(weightKg = 7.4))), "forbidden", notAuthor)
        assertRejected(push(partner, delete(sent.id)), "forbidden", notAuthor)

        val noChild = "No se encontró ese perfil"
        val outsiderChild = transaction(factory.database) { child(outsider, birthDate = "2026-01-10") }
        assertRejected(push(outsider, upsert(sent.copy(weightKg = 7.4))), "child_not_found", noChild)
        assertRejected(push(outsider, upsert(sent.copy(childId = outsiderChild.toString()))), "child_not_found", noChild)
        assertRejected(push(outsider, delete(sent.id)), "child_not_found", noChild)
        assertRejected(push(outsider, upsert(data(measuredOn = "2026-06-11"))), "child_not_found", noChild)
        assertRejected(push(owner, upsert(data(target = UUID.randomUUID()))), "child_not_found", noChild)

        // Quien deja de ser tutor tampoco cambia lo que cargó.
        sql("UPDATE guardianships SET deleted_at = now() WHERE account_id = '${owner.accountId}'")
        assertRejected(push(owner, upsert(sent.copy(weightKg = 7.4))), "child_not_found", noChild)
        assertRejected(push(owner, delete(sent.id)), "child_not_found", noChild)
        assertEquals(listOf(row(sent)), rows(partner))
        assertEquals(version, transaction(factory.database) { MeasurementsTable.selectAll().single()[MeasurementsTable.syncVersion] })
    }

    @Test fun `RF-CRE-02 borrar deja una lapida sin valores y la medicion no vuelve`() {
        val sent = data()
        val created = applied(push(owner, upsert(sent)))!!
        val deleted = applied(push(owner, delete(sent.id)))!!
        assertTrue(deleted > created)
        assertEquals(deleted, applied(push(owner, delete(sent.id)))) // Repetido: mismo resultado.
        assertNull(applied(push(owner, delete(UUID.randomUUID().toString())))) // Nunca existió: nada que borrar.

        val tombstone = rows(partner, cursor = created).single()
        assertEquals(MeasurementRow(sent.id, sent.childId, sent.measuredOn, null, null, null, null, false,
            owner.accountId.toString(), AuthorRole.GUARDIAN, deleted = true), tombstone)
        assertTrue(snapshot(partner).isEmpty())
        assertRejected(push(owner, upsert(sent)), "measurement_not_found", "No se encontró esa medición")
        transaction(factory.database) {
            assertEquals(clock.now, MeasurementsTable.selectAll().single()[MeasurementsTable.deletedAt])
        }
    }

    @Test fun `14 una medicion no se pasa a otro perfil`() {
        val sibling = transaction(factory.database) { child(owner, birthDate = "2026-01-10") }
        val sent = data()
        applied(push(owner, upsert(sent)))
        assertRejected(push(owner, upsert(sent.copy(childId = sibling.toString()))), "invalid_input", "Una medición no se puede pasar a otro perfil")
        assertEquals(listOf(sent.childId), snapshot().map { it.childId })
    }

    @Test fun `RN-HIJ-09 un perfil finalizado no admite mediciones nuevas cambios ni borrados`() {
        val sent = data()
        val version = applied(push(owner, upsert(sent)))
        sql("UPDATE children SET status = 'FINALIZED' WHERE id = '$child'")
        assertEquals(version, applied(push(owner, upsert(sent)))) // El reenvío de lo ya guardado sigue respondiendo igual.
        val finalized = "Este perfil está finalizado y no admite cambios"
        assertRejected(push(owner, upsert(sent.copy(weightKg = 7.4))), "business_rule", finalized, "RN-HIJ-09")
        assertRejected(push(owner, upsert(data(measuredOn = "2026-06-11"))), "business_rule", finalized, "RN-HIJ-09")
        assertRejected(push(owner, delete(sent.id)), "business_rule", finalized, "RN-HIJ-09")
        assertEquals(listOf(row(sent)), snapshot())
    }

    @Test fun `14 una mutacion rechazada no deja nada y no frena a las demas`() {
        val results = sync.push(owner, SyncPushRequest(listOf(
            upsert(data()), upsert(data(measuredOn = "2026-06-11", weightKg = 0.0)), upsert(data(measuredOn = "2026-06-12")),
        ))).results
        assertEquals(listOf(SyncMutationStatus.APPLIED, SyncMutationStatus.REJECTED, SyncMutationStatus.APPLIED), results.map { it.status })
        assertEquals(listOf("2026-06-10", "2026-06-12"), snapshot().map { it.measuredOn })
    }

    @Test fun `RF-HIJ-09 CA1 eliminar el perfil borra sus mediciones y sus lapidas`() {
        val children = ChildService(factory.database, clock, productionChildPurgers())
        val solo = transaction(factory.database) { child(owner, birthDate = "2026-01-10") }
        val kept = data()
        applied(push(owner, upsert(kept)))
        val live = data(target = solo)
        val removed = data(target = solo, measuredOn = "2026-06-11")
        applied(push(owner, upsert(live))); applied(push(owner, upsert(removed))); applied(push(owner, delete(removed.id)))

        children.delete(owner, solo, ChildDeletionExpectation.DELETE)
        assertEquals(listOf(kept.id), transaction(factory.database) { MeasurementsTable.selectAll().map { it[MeasurementsTable.id].toString() } })
    }

    @Test fun `RF-HIJ-09 CA2 si quedan otros tutores las mediciones quedan para ellos`() {
        val children = ChildService(factory.database, clock, productionChildPurgers())
        val mine = data()
        val theirs = data(measuredOn = "2026-06-11")
        applied(push(owner, upsert(mine))); applied(push(partner, upsert(theirs)))

        children.delete(owner, child, ChildDeletionExpectation.LEAVE)
        assertEquals(setOf(row(mine), row(theirs, author = partner)), snapshot(partner).toSet())
        assertTrue(rows(owner).isEmpty())
    }

    @Test fun `RNF-PRI-03 las mediciones guardadas no exponen datos en toString`() {
        val sent = data()
        applied(push(owner, upsert(sent)))
        val stored = transaction(factory.database) { MeasurementRepository().find(UUID.fromString(sent.id))!! }
        val logs = listOf(stored, stored.values).joinToString()
        for (sensitive in listOf("2026-06-10", "7.25", "65.5", "42.0", sent.childId, owner.accountId.toString())) {
            assertFalse(logs.contains(sensitive), sensitive)
        }
    }

    private class FixedClock(var now: Instant) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }
}
