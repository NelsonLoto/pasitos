package com.pasitos.backend.child

import com.pasitos.backend.auth.Caller
import com.pasitos.backend.common.AccessPolicy
import com.pasitos.backend.common.ApiException
import com.pasitos.backend.common.ChildAccess
import com.pasitos.backend.common.childNotFound
import com.pasitos.backend.common.forbidden
import com.pasitos.backend.guardianship.GuardianshipRepository
import com.pasitos.backend.sync.SyncRepository
import com.pasitos.shared.api.ErrorCode
import com.pasitos.shared.api.ErrorResponse
import com.pasitos.shared.api.child.*
import com.pasitos.shared.time.argentinaToday
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.Clock
import java.util.UUID

/**
 * Borra, dentro de la transacción de la eliminación, los datos de un niño que guarda otro dominio
 * (11 · Backend §4). Cada dominio registra el suyo en Dependencies.kt; sin él, la clave foránea con
 * ON DELETE RESTRICT impide borrar el niño.
 */
fun interface ChildDataPurger {
    fun purge(childId: UUID)
}

/** Hijos: alta, lectura y edición (RF-HIJ-01 a 03) y eliminación (RF-HIJ-09). Las rutas solo traducen HTTP. */
class ChildService(
    private val database: Database,
    private val clock: Clock,
    private val purgers: List<ChildDataPurger> = emptyList(),
    private val children: ChildRepository = ChildRepository(),
    private val guardianships: GuardianshipRepository = GuardianshipRepository(),
    private val access: AccessPolicy = AccessPolicy(guardianships),
    private val sync: SyncRepository = SyncRepository(),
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
            val stored = children.find(childId) ?: throw childNotFound()
            if (data.birthDate != stored.data.birthDate) ChildRules.requireBirthDateInRange(data.birthDate, argentinaToday(clock))
            children.update(childId, data)
            children.find(childId)!!.toResponse()
        }
    }

    fun deletionPreview(caller: Caller, childId: UUID): DeletionPreviewResponse = transaction(database) {
        access.require(caller, childId)
        DeletionPreviewResponse(onlyGuardian = guardianships.active(childId).size == 1)
    }

    /**
     * RF-HIJ-09. El único tutor elimina el perfil con todos sus datos (CA1); con otros tutores, deja de
     * serlo y, si era principal, el rol pasa al secundario más antiguo (CA2). En los dos casos queda una
     * revocación para su cuenta, así sus otros teléfonos borran al niño.
     *
     * La fila del niño se bloquea antes de leer los tutores: dos eliminaciones a la vez se ordenan, y la
     * segunda ve lo que hizo la primera. Si ya no coincide con [expected], no cambia nada.
     */
    fun delete(caller: Caller, childId: UUID, expected: ChildDeletionExpectation) = transaction(database) {
        // Primero el bloqueo de la sincronización, en el mismo orden que /sync/push, para no trabarse con él.
        sync.lockForWrite()
        children.find(childId, forUpdate = true) ?: throw childNotFound()
        val role = access.require(caller, childId)
        val guardians = guardianships.active(childId)
        val onlyGuardian = guardians.size == 1
        if (ChildDeletionExpectation.of(DeletionPreviewResponse(onlyGuardian)) != expected) throw previewOutdated()
        if (onlyGuardian) {
            purgers.forEach { it.purge(childId) }
            guardianships.deleteAll(childId)
            children.delete(childId)
        } else {
            guardianships.leave(childId, caller.accountId, clock.instant())
            if (role == ChildAccess.PRINCIPAL_GUARDIAN) {
                guardianships.promote(childId, guardians.first { it.accountId != caller.accountId }.accountId)
            }
        }
        sync.recordRevocation(caller.accountId, childId)
    }

    private fun previewOutdated() = ApiException(HttpStatusCode.Conflict, ErrorResponse(ErrorCode.DELETION_PREVIEW_OUTDATED,
        "Cambiaron los tutores de este perfil. Revisá de nuevo qué va a pasar antes de confirmar"))

    private fun childIdInUse() = ApiException(HttpStatusCode.Conflict,
        ErrorResponse(ErrorCode.CHILD_ID_IN_USE, "Ese perfil ya existe. Revisá la lista de tus hijos"))
}
