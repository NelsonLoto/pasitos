package com.pasitos.backend.measurement

import com.pasitos.backend.auth.Caller
import com.pasitos.backend.child.ChildDataPurger
import com.pasitos.backend.child.ChildRepository
import com.pasitos.backend.common.AccessPolicy
import com.pasitos.backend.common.ChildAccess
import com.pasitos.backend.sync.SyncApplied
import com.pasitos.backend.sync.SyncEntity
import com.pasitos.backend.sync.SyncOperation
import com.pasitos.backend.sync.SyncRejection
import com.pasitos.backend.sync.SyncRow
import com.pasitos.backend.sync.syncUuid
import com.pasitos.shared.api.AuthorRole
import com.pasitos.shared.api.ErrorCode
import com.pasitos.shared.api.child.ChildStatus
import com.pasitos.shared.api.measurement.MeasurementData
import com.pasitos.shared.api.measurement.MeasurementSync
import com.pasitos.shared.api.measurement.measurementProblems
import com.pasitos.shared.time.argentinaToday
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.time.Clock
import java.util.UUID

/**
 * MEASUREMENT en la sincronización (RF-CRE-01 y RF-CRE-02; 14 §3.1). Es la única entidad que la app
 * escribe en I1, y solo por /sync/push (ADR-28). Las reglas van en este orden, así una mutación
 * reenviada siempre recibe la misma respuesta:
 *
 * - UPSERT: datos legibles → si la medición existe: acceso al niño, autoría, que no esté borrada, que
 *   no cambie de niño y, si los datos son los mismos, APPLIED sin volver a validar → si es nueva, acceso
 *   al niño → perfil no finalizado (RN-HIJ-09) → measurementProblems → RN-CRE-12 → guardar.
 * - DELETE: si no existe, APPLIED → acceso al niño → autoría → si ya estaba borrada, APPLIED →
 *   perfil no finalizado → lápida.
 *
 * Sin acceso se responde como si el niño no existiera, para no revelar que existe. Corre dentro de la
 * transacción de SyncService, después de su bloqueo de escritura: dos mutaciones no se cruzan.
 */
class MeasurementSyncEntity(
    private val clock: Clock,
    private val measurements: MeasurementRepository = MeasurementRepository(),
    private val children: ChildRepository = ChildRepository(),
    private val access: AccessPolicy = AccessPolicy(),
) : SyncEntity {
    override val name = MeasurementSync.ENTITY
    override val collectionName = MeasurementSync.COLLECTION

    override fun changesSince(caller: Caller, childIds: Set<UUID>, cursor: Long, limit: Int) =
        measurements.changesSince(childIds, cursor, limit).map { SyncRow(it.syncVersion, it.childId, it.toJson()) }

    override fun snapshot(caller: Caller, childId: UUID): List<JsonObject> = measurements.live(childId).map { it.toJson() }

    override fun apply(caller: Caller, op: SyncOperation, data: JsonObject): SyncApplied = when (op) {
        SyncOperation.UPSERT -> upsert(caller, data)
        SyncOperation.DELETE -> delete(caller, data)
    }

    private fun upsert(caller: Caller, data: JsonObject): SyncApplied {
        val request = try {
            lenient.decodeFromJsonElement(MeasurementData.serializer(), data)
        } catch (_: IllegalArgumentException) {
            // SerializationException es un IllegalArgumentException. El detalle puede repetir lo ingresado: no se devuelve.
            throw SyncRejection(ErrorCode.INVALID_INPUT.wireName, "Los datos de la medición no son válidos")
        }
        val id = measurementId(data)
        val childId = syncUuid(request.childId)
            ?: throw SyncRejection(ErrorCode.INVALID_INPUT.wireName, "Los identificadores deben ser UUID válidos")

        val stored = measurements.find(id)
        if (stored != null) {
            requireAuthorWithAccess(caller, stored)
            if (stored.deleted) throw measurementNotFound()
            if (stored.childId != childId) {
                throw SyncRejection(ErrorCode.INVALID_INPUT.wireName, "Una medición no se puede pasar a otro perfil")
            }
            if (stored.values.sameAs(request)) return SyncApplied(stored.syncVersion)
        } else if (access.accessTo(caller, childId) == ChildAccess.NONE) {
            throw childNotFound()
        }

        val child = children.find(childId) ?: throw childNotFound()
        if (child.status == ChildStatus.FINALIZED) throw finalized()
        measurementProblems(request, child.data.birthDate, argentinaToday(clock)).firstOrNull()?.let {
            throw SyncRejection(ErrorCode.INVALID_INPUT.wireName, it.message)
        }
        val values = MeasurementValues.of(request)
        if (measurements.hasOtherOnDate(childId, caller.accountId, values.measuredOn, exceptId = id)) {
            throw SyncRejection(ErrorCode.BUSINESS_RULE.wireName, "Ya cargaste una medición en esa fecha", rule = "RN-CRE-12")
        }
        if (stored == null) {
            // I1: solo escriben los tutores. El rol de pediatra llega con las consultas (I4).
            measurements.insert(id, childId, values, caller.accountId, AuthorRole.GUARDIAN)
        } else {
            measurements.update(id, values)
        }
        return SyncApplied(measurements.version(id))
    }

    private fun delete(caller: Caller, data: JsonObject): SyncApplied {
        val stored = measurements.find(measurementId(data)) ?: return SyncApplied(null)
        requireAuthorWithAccess(caller, stored)
        if (stored.deleted) return SyncApplied(stored.syncVersion)
        val child = children.find(stored.childId) ?: throw childNotFound()
        if (child.status == ChildStatus.FINALIZED) throw finalized()
        measurements.softDelete(stored.id, clock.instant())
        return SyncApplied(measurements.version(stored.id))
    }

    /** Primero el acceso: a quien no es tutor no se le revela que la medición existe. */
    private fun requireAuthorWithAccess(caller: Caller, stored: StoredMeasurement) {
        if (access.accessTo(caller, stored.childId) == ChildAccess.NONE) throw childNotFound()
        if (stored.authorAccountId != caller.accountId) {
            throw SyncRejection(ErrorCode.FORBIDDEN.wireName, "Solo quien cargó la medición puede cambiarla")
        }
    }

    /** SyncService ya verificó que `data.id` es un UUID; se vuelve a leer sin suponerlo. */
    private fun measurementId(data: JsonObject): UUID = syncUuid((data["id"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        ?: throw SyncRejection(ErrorCode.INVALID_INPUT.wireName, "Los identificadores deben ser UUID válidos")

    private fun StoredMeasurement.toJson() = Json.encodeToJsonElement(toRow()).jsonObject

    private fun childNotFound() = SyncRejection(ErrorCode.CHILD_NOT_FOUND.wireName, "No se encontró ese perfil")
    private fun measurementNotFound() = SyncRejection(ErrorCode.MEASUREMENT_NOT_FOUND.wireName, "No se encontró esa medición")
    private fun finalized() =
        SyncRejection(ErrorCode.BUSINESS_RULE.wireName, "Este perfil está finalizado y no admite cambios", rule = "RN-HIJ-09")

    private companion object {
        /** La app puede reenviar una MeasurementRow tal como la recibió: el autor y `deleted` se ignoran. */
        val lenient = Json { ignoreUnknownKeys = true }
    }
}

/** Las mediciones de un perfil eliminado se borran físicamente, con el perfil (RF-HIJ-09 CA1, RN-HIJ-08). */
class MeasurementPurger(private val measurements: MeasurementRepository = MeasurementRepository()) : ChildDataPurger {
    override fun purge(childId: UUID) = measurements.deleteAllOf(childId)
}
