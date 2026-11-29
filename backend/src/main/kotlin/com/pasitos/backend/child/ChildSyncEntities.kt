package com.pasitos.backend.child

import com.pasitos.backend.auth.Caller
import com.pasitos.backend.guardianship.GuardianshipChange
import com.pasitos.backend.guardianship.GuardianshipRepository
import com.pasitos.backend.sync.SyncEntity
import com.pasitos.backend.sync.SyncRow
import com.pasitos.shared.api.child.ChildResponse
import com.pasitos.shared.api.child.ChildSync
import com.pasitos.shared.api.child.GuardianshipRow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.UUID

// CHILD y GUARDIANSHIP en la sincronización (14 §3.1). Son de solo lectura: se escriben por REST, y
// /sync/push las rechaza con el apply por defecto de SyncEntity.

/** Cada fila tiene los campos de [ChildResponse] y `deleted`, que siempre es false: el perfil se borra físicamente. */
class ChildSyncEntity(private val children: ChildRepository = ChildRepository()) : SyncEntity {
    override val name = ChildSync.CHILD_ENTITY
    override val collectionName = ChildSync.CHILDREN_COLLECTION

    override fun changesSince(caller: Caller, childIds: Set<UUID>, cursor: Long, limit: Int) =
        children.changesSince(childIds, cursor, limit).map { (version, child) -> SyncRow(version, child.id, child.toRow()) }

    override fun snapshot(caller: Caller, childId: UUID): List<JsonObject> = listOfNotNull(children.find(childId)?.toRow())

    private fun StoredChild.toRow() = JsonObject(Json.encodeToJsonElement(toResponse()).jsonObject + ("deleted" to JsonPrimitive(false)))
}

/** Solo ids, rol y `deleted`: los nombres de los tutores se piden por REST. */
class GuardianshipSyncEntity(private val guardianships: GuardianshipRepository = GuardianshipRepository()) : SyncEntity {
    override val name = ChildSync.GUARDIANSHIP_ENTITY
    override val collectionName = ChildSync.GUARDIANSHIPS_COLLECTION

    override fun changesSince(caller: Caller, childIds: Set<UUID>, cursor: Long, limit: Int) =
        guardianships.changesSince(childIds, cursor, limit).map { SyncRow(it.syncVersion, it.childId, it.toRow()) }

    override fun snapshot(caller: Caller, childId: UUID): List<JsonObject> = guardianships.live(childId).map { it.toRow() }

    private fun GuardianshipChange.toRow() =
        Json.encodeToJsonElement(GuardianshipRow(childId.toString(), accountId.toString(), role, deleted)).jsonObject
}
