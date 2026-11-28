package com.pasitos.shared.api.child

import kotlinx.serialization.Serializable

// Contratos de /api/v1/children (RF-HIJ-01 a 03 y RF-HIJ-09; 12 · API) y de su sincronización (14 §3.1).

/** RN-HIJ-02: las tablas de crecimiento están separadas por sexo, por eso solo hay dos valores. */
@Serializable
enum class Sex { FEMALE, MALE }

/** RN-HIJ-09: FINALIZED llega en I6, cuando el niño cumple 15 años. */
@Serializable
enum class ChildStatus { ACTIVE, FINALIZED }

/** RN-HIJ-06: cada niño tiene un solo PRINCIPAL y cualquier cantidad de SECONDARY. */
@Serializable
enum class GuardianshipRole { PRINCIPAL, SECONDARY }

/**
 * Avatares predefinidos, en el orden en que los ofrece el selector (RN-HIJ-11: no hay fotos). El
 * backend acepta una de estas claves o nulo. El dibujo de cada una lo define la app y puede cambiar sin
 * que cambie la clave, que ya está guardada en los perfiles.
 */
val AVATAR_KEYS: List<String> = listOf("rabbit", "bird", "bee", "paw", "flower", "tree", "sun", "star")

/** Texto que el tutor marca al dar de alta a un hijo (RF-HIJ-01). */
const val GUARDIAN_DECLARATION_TEXT: String = "Soy madre, padre o representante legal de este niño o niña"

/** Versión de [GUARDIAN_DECLARATION_TEXT] que se guarda en consents. Sube si cambia el texto. */
const val GUARDIAN_DECLARATION_VERSION: String = "1"

/**
 * `POST /children` (RF-HIJ-01). La app genera [id] con un UUID aleatorio y lo reusa si tiene que
 * reintentar: reenviar el mismo alta no crea otro niño (12 · API).
 */
@Serializable
data class CreateChildRequest(
    val id: String,
    val firstName: String,
    val lastName: String,
    val sex: Sex,
    /** Fecha del calendario argentino, por ejemplo `"2026-06-15"` (ADR-26). */
    val birthDate: String,
    /** Nulo cuando el tutor elige "No lo sé" (RN-HIJ-03). */
    val gestationalWeeks: Int?,
    val birthWeightKg: Double? = null,
    val birthLengthCm: Double? = null,
    val birthHeadCircumferenceCm: Double? = null,
    /** Una de [AVATAR_KEYS], o nulo. */
    val avatarKey: String? = null,
    /** El tutor marcó [GUARDIAN_DECLARATION_TEXT]. Si es `false`, el alta se rechaza. */
    val representationDeclared: Boolean,
) {
    override fun toString() = "CreateChildRequest(id=$id, data=[redacted])"
}

/**
 * `PATCH /children/{id}` (RF-HIJ-02 y RF-HIJ-03). Reemplaza todos los campos editables: la app manda
 * el formulario completo, y un campo opcional que no viene queda vacío.
 */
@Serializable
data class UpdateChildRequest(
    val firstName: String,
    val lastName: String,
    val sex: Sex,
    val birthDate: String,
    val gestationalWeeks: Int?,
    val birthWeightKg: Double? = null,
    val birthLengthCm: Double? = null,
    val birthHeadCircumferenceCm: Double? = null,
    val allergies: String? = null,
    val relevantHistory: String? = null,
    val avatarKey: String? = null,
) {
    override fun toString() = "UpdateChildRequest(data=[redacted])"
}

/** Perfil de un niño. Es también el contenido de cada fila de [ChildSync.CHILDREN_COLLECTION]. */
@Serializable
data class ChildResponse(
    val id: String,
    val firstName: String,
    val lastName: String,
    val sex: Sex,
    val birthDate: String,
    /** 40 si el tutor eligió "No lo sé", así los cálculos siempre tienen un número (RN-HIJ-03). */
    val gestationalWeeks: Int,
    val gestationalWeeksUnknown: Boolean,
    val birthWeightKg: Double?,
    val birthLengthCm: Double?,
    val birthHeadCircumferenceCm: Double?,
    val allergies: String?,
    val relevantHistory: String?,
    val avatarKey: String?,
    val status: ChildStatus,
) {
    override fun toString() = "ChildResponse(id=$id, data=[redacted])"
}

/** `GET /children/{id}/deletion-preview` (RF-HIJ-09). */
@Serializable
data class DeletionPreviewResponse(
    /** `true`: es el único tutor y se elimina todo (CA1). `false`: deja de ser tutor y el perfil sigue (CA2). */
    val onlyGuardian: Boolean,
)

/**
 * Valor de `?expect=` en `DELETE /children/{id}`: lo que mostró la vista previa. Si cambió, el
 * servidor no elimina nada y responde 409 `deletion_preview_outdated`.
 */
enum class ChildDeletionExpectation(val wireName: String) {
    DELETE("delete"),
    LEAVE("leave"),
    ;

    companion object {
        const val QUERY_PARAMETER: String = "expect"

        fun of(preview: DeletionPreviewResponse): ChildDeletionExpectation = if (preview.onlyGuardian) DELETE else LEAVE

        fun fromWireName(value: String?): ChildDeletionExpectation? = entries.firstOrNull { it.wireName == value }
    }
}

/**
 * Una fila de [ChildSync.GUARDIANSHIPS_COLLECTION]. Lleva solo identificadores y el rol: los nombres de
 * los tutores se piden por REST (`GET /children/{id}/guardians`). La identifica el par [childId] y
 * [accountId].
 */
@Serializable
data class GuardianshipRow(
    val childId: String,
    val accountId: String,
    val role: GuardianshipRole,
    /** `true` cuando esa cuenta dejó de ser tutor del niño. */
    val deleted: Boolean,
)

/**
 * Entidades de este dominio en la sincronización (14 §3.1). Las dos son de solo lectura: se escriben
 * por REST, y `/sync/push` las rechaza.
 *
 * Una fila de `children` tiene los campos de [ChildResponse] y `deleted`. Al eliminar a un niño no
 * queda una fila borrada, porque se elimina físicamente: los teléfonos se enteran por `revokedChildIds`.
 */
object ChildSync {
    const val CHILD_ENTITY: String = "CHILD"
    const val CHILDREN_COLLECTION: String = "children"
    const val GUARDIANSHIP_ENTITY: String = "GUARDIANSHIP"
    const val GUARDIANSHIPS_COLLECTION: String = "guardianships"
}
