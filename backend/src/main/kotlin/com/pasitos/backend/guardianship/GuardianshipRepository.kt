package com.pasitos.backend.guardianship

import com.pasitos.backend.guardianship.GuardianshipsTable as G
import com.pasitos.shared.api.child.GuardianshipRole
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import java.time.Instant
import java.util.UUID

data class Guardian(val accountId: UUID, val role: GuardianshipRole)

/** Una fila de guardianships con su versión, para la sincronización (14 §3.1). */
data class GuardianshipChange(val syncVersion: Long, val childId: UUID, val accountId: UUID, val role: GuardianshipRole, val deleted: Boolean)

/** Solo SQL; las transacciones las delimita el servicio que lo usa. */
class GuardianshipRepository {
    /** Rol vigente de la cuenta en ese niño, o nulo si no es su tutor. */
    fun activeRole(childId: UUID, accountId: UUID): GuardianshipRole? = G.select(G.role)
        .where { (G.childId eq childId) and (G.accountId eq accountId) and G.deletedAt.isNull() }
        .singleOrNull()?.let { GuardianshipRole.valueOf(it[G.role]) }

    /** Tutores vigentes, del más antiguo al más nuevo. */
    fun active(childId: UUID): List<Guardian> = G.selectAll().where { (G.childId eq childId) and G.deletedAt.isNull() }
        .orderBy(G.createdAt to SortOrder.ASC, G.accountId to SortOrder.ASC)
        .map { Guardian(it[G.accountId], GuardianshipRole.valueOf(it[G.role])) }

    fun insert(childId: UUID, accountId: UUID, role: GuardianshipRole) {
        G.insert {
            it[G.childId] = childId; it[G.accountId] = accountId; it[G.role] = role.name
            it[syncVersion] = 0 // Lo asigna el trigger.
        }
    }

    /** La fila queda como lápida, así la baja llega a los teléfonos de los demás tutores (14). */
    fun leave(childId: UUID, accountId: UUID, now: Instant) {
        G.update({ (G.childId eq childId) and (G.accountId eq accountId) }) { it[deletedAt] = now }
    }

    fun promote(childId: UUID, accountId: UUID) {
        G.update({ (G.childId eq childId) and (G.accountId eq accountId) }) { it[role] = GuardianshipRole.PRINCIPAL.name }
    }

    /** Solo al eliminar el perfil, cuando no queda ningún teléfono al que avisarle con una lápida. */
    fun deleteAll(childId: UUID) {
        G.deleteWhere { G.childId eq childId }
    }

    /** Ascendente, con las lápidas, solo de [childIds]. */
    fun changesSince(childIds: Set<UUID>, cursor: Long, limit: Int): List<GuardianshipChange> = G.selectAll()
        .where { (G.childId inList childIds) and (G.syncVersion greater cursor) }
        .orderBy(G.syncVersion).limit(limit).map(::change)

    fun live(childId: UUID): List<GuardianshipChange> = G.selectAll().where { (G.childId eq childId) and G.deletedAt.isNull() }
        .orderBy(G.syncVersion).map(::change)

    private fun change(row: ResultRow) = GuardianshipChange(
        row[G.syncVersion], row[G.childId], row[G.accountId], GuardianshipRole.valueOf(row[G.role]), row[G.deletedAt] != null,
    )
}
