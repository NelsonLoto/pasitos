package com.pasitos.backend.child

import com.pasitos.backend.auth.Caller
import com.pasitos.backend.common.AccessPolicy
import com.pasitos.backend.common.ApiException
import com.pasitos.backend.common.ChildAccess
import com.pasitos.backend.common.childNotFound
import com.pasitos.backend.common.forbidden
import com.pasitos.backend.guardianship.GuardianshipRepository
import com.pasitos.shared.api.ErrorCode
import com.pasitos.shared.api.ErrorResponse
import com.pasitos.shared.api.child.ChildResponse
import com.pasitos.shared.api.child.CreateChildRequest
import com.pasitos.shared.api.child.GuardianshipRole
import com.pasitos.shared.api.child.UpdateChildRequest
import com.pasitos.shared.time.argentinaToday
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.Clock
import java.util.UUID

/** Alta, lectura y edición de hijos (RF-HIJ-01 a 03). Las rutas solo traducen HTTP. */
class ChildService(
    private val database: Database,
    private val clock: Clock,
    private val children: ChildRepository = ChildRepository(),
    private val guardianships: GuardianshipRepository = GuardianshipRepository(),
    private val access: AccessPolicy = AccessPolicy(guardianships),
) {
    /** [created] es `false` cuando ese alta ya se había guardado y la app la reenvió. */
    data class Creation(val child: ChildResponse, val created: Boolean)

    /**
     * El id lo genera la app, así un alta reenviada después de un error de red no crea otro niño. Si dos
     * llegan a la vez, la segunda choca con la clave primaria; Exposed repite la transacción y en el
     * segundo intento la trata como un reenvío.
     */
    fun create(caller: Caller, request: CreateChildRequest): Creation {
        val (id, data) = ChildRules.create(request)
        ChildRules.requireBirthDateInRange(data.birthDate, argentinaToday(clock))
        return transaction(database) {
            if (!children.isGuardianAccount(caller.accountId)) throw forbidden("Tu cuenta no tiene perfil de tutor")
            val stored = children.find(id)
            if (stored != null) {
                // Mismo mensaje en los dos casos: no revela nada del niño de otra cuenta.
                if (stored.createdBy != caller.accountId || access.accessTo(caller, id) == ChildAccess.NONE ||
                    !stored.data.sameCreationAs(data)) throw childIdInUse()
                return@transaction Creation(stored.toResponse(), created = false)
            }
            children.insert(id, data, caller.accountId)
            guardianships.insert(id, caller.accountId, GuardianshipRole.PRINCIPAL)
            children.insertDeclaration(caller.accountId, id, clock.instant())
            Creation(children.find(id)!!.toResponse(), created = true)
        }
    }

    fun get(caller: Caller, childId: UUID): ChildResponse = transaction(database) {
        access.require(caller, childId)
        (children.find(childId) ?: throw childNotFound()).toResponse()
    }

    /** RF-HIJ-02 y 03. RN-HIJ-01 solo se vuelve a verificar si cambia la fecha de nacimiento. */
    fun update(caller: Caller, childId: UUID, request: UpdateChildRequest): ChildResponse {
        val data = ChildRules.update(request)
        return transaction(database) {
            access.require(caller, childId)
            val stored = children.find(childId, forUpdate = true) ?: throw childNotFound()
            if (data.birthDate != stored.data.birthDate) ChildRules.requireBirthDateInRange(data.birthDate, argentinaToday(clock))
            children.update(childId, data)
            children.find(childId)!!.toResponse()
        }
    }

    private fun childIdInUse() = ApiException(HttpStatusCode.Conflict,
        ErrorResponse(ErrorCode.CHILD_ID_IN_USE, "Ese perfil ya existe. Revisá la lista de tus hijos"))
}
