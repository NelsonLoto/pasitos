package com.pasitos.backend.child

import com.pasitos.backend.account.AccountsTable
import com.pasitos.backend.account.ConsentsTable
import com.pasitos.backend.child.ChildrenTable as C
import com.pasitos.shared.api.child.ChildResponse
import com.pasitos.shared.api.child.ChildStatus
import com.pasitos.shared.api.child.GUARDIAN_DECLARATION_VERSION
import com.pasitos.shared.api.child.Sex
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import java.time.Instant
import java.util.UUID

internal data class StoredChild(val id: UUID, val createdBy: UUID, val status: ChildStatus, val data: ChildData) {
    fun toResponse() = ChildResponse(
        id.toString(), data.firstName, data.lastName, data.sex, data.birthDate.toString(), data.gestationalWeeks,
        data.gestationalWeeksUnknown, data.birthWeightKg?.toDouble(), data.birthLengthCm?.toDouble(),
        data.birthHeadCircumferenceCm?.toDouble(), data.allergies, data.relevantHistory, data.avatarKey, status,
    )

    override fun toString() = "StoredChild(id=$id)"
}

/** Solo SQL y mapeos; las transacciones y las reglas son de ChildService. */
class ChildRepository {
    internal fun find(id: UUID, forUpdate: Boolean = false): StoredChild? = C.selectAll().where { C.id eq id }
        .let { if (forUpdate) it.forUpdate() else it }.singleOrNull()?.let(::stored)

    internal fun insert(id: UUID, data: ChildData, createdBy: UUID) {
        C.insert {
            it[C.id] = id; it[createdByAccountId] = createdBy; it[syncVersion] = 0 // Lo asigna el trigger.
            write(it, data)
        }
    }

    internal fun update(id: UUID, data: ChildData) {
        C.update({ C.id eq id }) { write(it, data) }
    }

    /** Borrado físico (RN-HIJ-08). Sus consentimientos e invitaciones se borran en cascada. */
    internal fun delete(id: UUID) {
        C.deleteWhere { C.id eq id }
    }

    /** Ascendente, solo de [childIds]. No hay lápidas: un perfil eliminado se borra físicamente. */
    internal fun changesSince(childIds: Set<UUID>, cursor: Long, limit: Int): List<Pair<Long, StoredChild>> = C.selectAll()
        .where { (C.id inList childIds) and (C.syncVersion greater cursor) }
        .orderBy(C.syncVersion).limit(limit).map { it[C.syncVersion] to stored(it) }

    /** RF-HIJ-01: la declaración de representación queda como consentimiento, con la versión del texto. */
    internal fun insertDeclaration(accountId: UUID, childId: UUID, now: Instant) {
        ConsentsTable.insert {
            it[id] = UUID.randomUUID(); it[ConsentsTable.accountId] = accountId; it[type] = "GUARDIAN_DECLARATION"
            it[version] = GUARDIAN_DECLARATION_VERSION; it[ConsentsTable.childId] = childId; it[acceptedAt] = now
        }
    }

    internal fun isGuardianAccount(accountId: UUID): Boolean =
        AccountsTable.select(AccountsTable.isGuardian).where { AccountsTable.id eq accountId }.singleOrNull()?.get(AccountsTable.isGuardian) == true

    private fun write(statement: org.jetbrains.exposed.sql.statements.UpdateBuilder<*>, data: ChildData) {
        statement[C.firstName] = data.firstName; statement[C.lastName] = data.lastName; statement[C.sex] = data.sex.name
        statement[C.birthDate] = data.birthDate; statement[C.gestationalWeeks] = data.gestationalWeeks
        statement[C.gestationalWeeksUnknown] = data.gestationalWeeksUnknown; statement[C.birthWeightKg] = data.birthWeightKg
        statement[C.birthLengthCm] = data.birthLengthCm; statement[C.birthHeadCircumferenceCm] = data.birthHeadCircumferenceCm
        statement[C.allergies] = data.allergies; statement[C.relevantHistory] = data.relevantHistory; statement[C.avatarKey] = data.avatarKey
    }

    private fun stored(row: ResultRow) = StoredChild(
        row[C.id], row[C.createdByAccountId], ChildStatus.valueOf(row[C.status]),
        ChildData(
            row[C.firstName], row[C.lastName], Sex.valueOf(row[C.sex]), row[C.birthDate], row[C.gestationalWeeks],
            row[C.gestationalWeeksUnknown], row[C.birthWeightKg], row[C.birthLengthCm], row[C.birthHeadCircumferenceCm],
            row[C.avatarKey], row[C.allergies], row[C.relevantHistory],
        ),
    )
}
