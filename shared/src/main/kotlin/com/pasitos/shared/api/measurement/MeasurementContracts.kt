package com.pasitos.shared.api.measurement

import com.pasitos.shared.api.AuthorRole
import kotlinx.serialization.Serializable

// Contratos de las mediciones (RF-CRE-01 y RF-CRE-02). Se escriben solo por /sync/push y se leen por
// /sync/changes y /sync/snapshot (ADR-28; 14 · Sincronización).

/** RN-CRE-03: forma de medir la longitud (acostado) o la talla (de pie). */
@Serializable
enum class LengthPosition { LYING, STANDING }

/**
 * Lo que la app envía en `data` de un UPSERT de [MeasurementSync.ENTITY]. El autor no viaja: es siempre
 * quien envía. El servidor ignora los campos que no conoce, así la app puede reenviar una
 * [MeasurementRow] tal como la recibió.
 *
 * Un DELETE envía solo `{ "id": "…" }`.
 */
@Serializable
data class MeasurementData(
    /** UUID que genera la app y reusa al reenviar (14 §3). */
    val id: String,
    val childId: String,
    /** Fecha del calendario argentino, por ejemplo `"2026-10-14"` (ADR-26). */
    val measuredOn: String,
    val weightKg: Double? = null,
    val lengthCm: Double? = null,
    /** Obligatoria si hay [lengthCm], y nula si no la hay. */
    val lengthPosition: LengthPosition? = null,
    val headCircumferenceCm: Double? = null,
    /** El tutor confirmó un valor atípico (RF-CRE-01, CA3). La confirmación llega en I2. */
    val outlierConfirmed: Boolean = false,
) {
    override fun toString() = "MeasurementData(id=$id, data=[redacted])"
}

/**
 * Una fila de [MeasurementSync.COLLECTION]. Una medición borrada llega con [deleted] y sin valores: la
 * app solo necesita el [id] para borrar su copia, y lo que el autor borró no vuelve a viajar.
 */
@Serializable
data class MeasurementRow(
    val id: String,
    val childId: String,
    val measuredOn: String,
    val weightKg: Double?,
    val lengthCm: Double?,
    val lengthPosition: LengthPosition?,
    val headCircumferenceCm: Double?,
    val outlierConfirmed: Boolean,
    val authorAccountId: String,
    val authorRole: AuthorRole,
    val deleted: Boolean,
) {
    override fun toString() = "MeasurementRow(id=$id, deleted=$deleted, data=[redacted])"
}

/** Nombres de la entidad en la sincronización (14 §3.1). Es la única que la app escribe en I1. */
object MeasurementSync {
    const val ENTITY: String = "MEASUREMENT"
    const val COLLECTION: String = "measurements"
}
