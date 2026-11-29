package com.pasitos.backend.common

import com.pasitos.backend.auth.Caller
import com.pasitos.backend.guardianship.GuardianshipRepository
import com.pasitos.shared.api.ErrorCode
import com.pasitos.shared.api.ErrorResponse
import com.pasitos.shared.api.child.GuardianshipRole
import io.ktor.http.HttpStatusCode
import java.util.UUID

/** CURRENT_PEDIATRICIAN queda reservado hasta el vínculo con pediatras (I3): ningún código lo devuelve. */
enum class ChildAccess { NONE, GUARDIAN, PRINCIPAL_GUARDIAN, CURRENT_PEDIATRICIAN }

/**
 * Acceso a los datos de un niño según la matriz de 01 · Actores y permisos (11 · Backend §4). Se usa
 * dentro de la transacción del servicio.
 */
class AccessPolicy(private val guardianships: GuardianshipRepository = GuardianshipRepository()) {
    fun accessTo(caller: Caller, childId: UUID): ChildAccess = when (guardianships.activeRole(childId, caller.accountId)) {
        GuardianshipRole.PRINCIPAL -> ChildAccess.PRINCIPAL_GUARDIAN
        GuardianshipRole.SECONDARY -> ChildAccess.GUARDIAN
        null -> ChildAccess.NONE
    }

    /** Sin acceso responde lo mismo que si el niño no existiera, para no revelar que existe. */
    fun require(caller: Caller, childId: UUID): ChildAccess =
        accessTo(caller, childId).takeIf { it != ChildAccess.NONE } ?: throw childNotFound()
}

fun childNotFound() = ApiException(HttpStatusCode.NotFound, ErrorResponse(ErrorCode.CHILD_NOT_FOUND, "No se encontró ese perfil"))
