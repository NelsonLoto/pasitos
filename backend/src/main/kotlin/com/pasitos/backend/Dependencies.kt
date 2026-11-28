package com.pasitos.backend

import com.pasitos.backend.child.ChildDataPurger
import com.pasitos.backend.child.ChildSyncEntity
import com.pasitos.backend.child.GuardianshipSyncEntity
import com.pasitos.backend.sync.SyncRegistry

/** Entidades de la sincronización. Cada dominio de I1 suma la suya al adaptarse (14 §3.1). */
fun productionSyncRegistry(): SyncRegistry = SyncRegistry(listOf(ChildSyncEntity(), GuardianshipSyncEntity()))

/**
 * Datos de un niño que guardan otros dominios y se borran al eliminar su perfil (RN-HIJ-08). Cada
 * dominio suma el suyo: las mediciones con I1-B6 y las vacunas con I1-B7.
 */
fun productionChildPurgers(): List<ChildDataPurger> = emptyList()
