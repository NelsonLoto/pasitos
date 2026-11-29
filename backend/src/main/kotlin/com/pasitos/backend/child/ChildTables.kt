package com.pasitos.backend.child

import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.javatime.CurrentTimestamp
import org.jetbrains.exposed.sql.javatime.date
import org.jetbrains.exposed.sql.javatime.timestamp

/**
 * Perfiles de los niños (13 · Base de datos). Tabla sincronizable: [syncVersion] lo asigna el trigger
 * de I0-08. Un perfil eliminado se borra físicamente (RN-HIJ-08), así que [deletedAt] no se usa. El
 * esquema lo crea Flyway.
 */
object ChildrenTable : Table("children") {
    val id = uuid("id")
    val firstName = text("first_name")
    val lastName = text("last_name")
    val sex = text("sex")
    val birthDate = date("birth_date")
    val gestationalWeeks = integer("gestational_weeks")
    val gestationalWeeksUnknown = bool("gestational_weeks_unknown").default(false)
    val birthWeightKg = decimal("birth_weight_kg", 6, 3).nullable()
    val birthLengthCm = decimal("birth_length_cm", 5, 1).nullable()
    val birthHeadCircumferenceCm = decimal("birth_head_circumference_cm", 5, 1).nullable()
    val allergies = text("allergies").nullable()
    val relevantHistory = text("relevant_history").nullable()
    val avatarKey = text("avatar_key").nullable()
    val status = text("status").default("ACTIVE")
    /** Sin FK: es autoría y queda aunque la cuenta se elimine (RN-CTA-08). */
    val createdByAccountId = uuid("created_by_account_id")
    val syncVersion = long("sync_version")
    val deletedAt = timestamp("deleted_at").nullable()
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").nullable()

    override val primaryKey = PrimaryKey(id)
}
