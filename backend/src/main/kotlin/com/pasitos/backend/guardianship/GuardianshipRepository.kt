package com.pasitos.backend.guardianship

import com.pasitos.backend.guardianship.GuardianshipsTable as G
import com.pasitos.shared.api.child.GuardianshipRole
import org.jetbrains.exposed.sql.*
import java.util.UUID

data class Guardian(val accountId: UUID, val role: GuardianshipRole)

/** Solo SQL; las transacciones las delimita el servicio que lo usa. */
class GuardianshipRepository {
    /** Rol vigente de la cuenta en ese niño, o nulo si no es su tutor. */
    fun activeRole(childId: UUID, accountId: UUID): GuardianshipRole? = G.select(G.role)
        .where { (G.childId eq childId) and (G.accountId eq accountId) and G.deletedAt.isNull() }
        .singleOrNull()?.let { GuardianshipRole.valueOf(it[G.role]) }

    fun insert(childId: UUID, accountId: UUID, role: GuardianshipRole) {
        G.insert {
            it[G.childId] = childId; it[G.accountId] = accountId; it[G.role] = role.name
            it[syncVersion] = 0 // Lo asigna el trigger.
        }
    }
}
