package com.pasitos.backend.measurement

import com.pasitos.backend.measurement.MeasurementsTable as M
import com.pasitos.shared.api.AuthorRole
import com.pasitos.shared.api.LENGTH_CM_DECIMALS
import com.pasitos.shared.api.WEIGHT_KG_DECIMALS
import com.pasitos.shared.api.measurement.LengthPosition
import com.pasitos.shared.api.measurement.MeasurementData
import com.pasitos.shared.api.measurement.MeasurementRow
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.statements.UpdateBuilder
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Valores de una medición ya validada, con la escala de cada columna. */
internal data class MeasurementValues(
    val measuredOn: LocalDate,
    val weightKg: BigDecimal?,
    val lengthCm: BigDecimal?,
    val lengthPosition: LengthPosition?,
    val headCircumferenceCm: BigDecimal?,
    val outlierConfirmed: Boolean,
) {
    /** Lo que la app envió coincide con lo guardado. Un valor que no se puede comparar no coincide. */
    fun sameAs(data: MeasurementData) = measuredOn.toString() == data.measuredOn && sameNumber(weightKg, data.weightKg) &&
        sameNumber(lengthCm, data.lengthCm) && lengthPosition == data.lengthPosition &&
        sameNumber(headCircumferenceCm, data.headCircumferenceCm) && outlierConfirmed == data.outlierConfirmed

    override fun toString() = "MeasurementValues([redacted])"

    companion object {
        /** Solo después de measurementProblems: la fecha es válida y los decimales entran en la columna. */
        fun of(data: MeasurementData) = MeasurementValues(
            LocalDate.parse(data.measuredOn), data.weightKg.scaled(WEIGHT_KG_DECIMALS), data.lengthCm.scaled(LENGTH_CM_DECIMALS),
            data.lengthPosition, data.headCircumferenceCm.scaled(LENGTH_CM_DECIMALS), data.outlierConfirmed,
        )

        /** UNNECESSARY: si hiciera falta redondear, es un error de validación y no se guarda nada. */
        private fun Double?.scaled(decimals: Int) = this?.let { BigDecimal(it.toString()).setScale(decimals, RoundingMode.UNNECESSARY) }

        private fun sameNumber(stored: BigDecimal?, sent: Double?) = when {
            stored == null || sent == null -> stored == null && sent == null
            !sent.isFinite() -> false
            else -> stored.compareTo(BigDecimal(sent.toString())) == 0
        }
    }
}

internal data class StoredMeasurement(
    val id: UUID,
    val childId: UUID,
    val authorAccountId: UUID,
    val authorRole: AuthorRole,
    val values: MeasurementValues,
    val syncVersion: Long,
    val deleted: Boolean,
) {
    /** Una lápida viaja sin valores: lo que el autor borró no vuelve a salir del servidor. */
    fun toRow() = MeasurementRow(
        id.toString(), childId.toString(), values.measuredOn.toString(),
        values.weightKg?.takeUnless { deleted }?.toDouble(), values.lengthCm?.takeUnless { deleted }?.toDouble(),
        values.lengthPosition?.takeUnless { deleted }, values.headCircumferenceCm?.takeUnless { deleted }?.toDouble(),
        values.outlierConfirmed, authorAccountId.toString(), authorRole, deleted,
    )

    override fun toString() = "StoredMeasurement(id=$id, deleted=$deleted)"
}

/** Solo SQL y mapeos; las transacciones las delimita quien lo usa y las reglas son de MeasurementSyncEntity. */
class MeasurementRepository {
    internal fun find(id: UUID): StoredMeasurement? = M.selectAll().where { M.id eq id }.singleOrNull()?.let(::stored)

    internal fun insert(id: UUID, childId: UUID, values: MeasurementValues, author: UUID, role: AuthorRole) {
        M.insert {
            it[M.id] = id; it[M.childId] = childId; it[authorAccountId] = author; it[authorRole] = role.name
            it[syncVersion] = 0 // Lo asigna el trigger.
            write(it, values)
        }
    }

    internal fun update(id: UUID, values: MeasurementValues) {
        M.update({ M.id eq id }) { write(it, values) }
    }

    /** Queda como lápida, así el borrado llega a los teléfonos de los demás tutores (14). */
    internal fun softDelete(id: UUID, now: Instant) {
        M.update({ M.id eq id }) { it[deletedAt] = now }
    }

    /** La versión que el trigger asignó en la última escritura. */
    internal fun version(id: UUID): Long = M.select(M.syncVersion).where { M.id eq id }.single()[M.syncVersion]

    /** RN-CRE-12: otra medición vigente del mismo autor, para ese niño y esa fecha. */
    internal fun hasOtherOnDate(childId: UUID, author: UUID, measuredOn: LocalDate, exceptId: UUID): Boolean = M.select(M.id)
        .where {
            (M.childId eq childId) and (M.authorAccountId eq author) and (M.measuredOn eq measuredOn) and
                M.deletedAt.isNull() and (M.id neq exceptId)
        }
        .limit(1).any()

    /** Ascendente, con las lápidas, solo de [childIds]. */
    internal fun changesSince(childIds: Set<UUID>, cursor: Long, limit: Int): List<StoredMeasurement> = M.selectAll()
        .where { (M.childId inList childIds) and (M.syncVersion greater cursor) }
        .orderBy(M.syncVersion).limit(limit).map(::stored)

    internal fun live(childId: UUID): List<StoredMeasurement> = M.selectAll().where { (M.childId eq childId) and M.deletedAt.isNull() }
        .orderBy(M.syncVersion).map(::stored)

    /** Solo al eliminar el perfil (RN-HIJ-08): no queda ningún teléfono al que avisarle con una lápida. */
    internal fun deleteAllOf(childId: UUID) {
        M.deleteWhere { M.childId eq childId }
    }

    private fun write(statement: UpdateBuilder<*>, values: MeasurementValues) {
        statement[M.measuredOn] = values.measuredOn; statement[M.weightKg] = values.weightKg
        statement[M.lengthCm] = values.lengthCm; statement[M.lengthPosition] = values.lengthPosition?.name
        statement[M.headCircumferenceCm] = values.headCircumferenceCm; statement[M.outlierConfirmed] = values.outlierConfirmed
    }

    private fun stored(row: ResultRow) = StoredMeasurement(
        row[M.id], row[M.childId], row[M.authorAccountId], AuthorRole.valueOf(row[M.authorRole]),
        MeasurementValues(
            row[M.measuredOn], row[M.weightKg], row[M.lengthCm], row[M.lengthPosition]?.let(LengthPosition::valueOf),
            row[M.headCircumferenceCm], row[M.outlierConfirmed],
        ),
        row[M.syncVersion], row[M.deletedAt] != null,
    )
}
