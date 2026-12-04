package com.pasitos.backend.measurement

import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.javatime.CurrentTimestamp
import org.jetbrains.exposed.sql.javatime.date
import org.jetbrains.exposed.sql.javatime.timestamp

/**
 * Mediciones de crecimiento (13 · Base de datos). Tabla sincronizable: [syncVersion] lo asigna el
 * trigger de I0-08. Una medición borrada queda como lápida con [deletedAt], así el borrado llega a los
 * teléfonos de los demás tutores (14). El esquema lo crea Flyway.
 */
object MeasurementsTable : Table("measurements") {
    val id = uuid("id")
    val childId = uuid("child_id")
    val measuredOn = date("measured_on")
    val weightKg = decimal("weight_kg", 6, 3).nullable()
    val lengthCm = decimal("length_cm", 5, 1).nullable()
    val lengthPosition = text("length_position").nullable()
    val headCircumferenceCm = decimal("head_circumference_cm", 5, 1).nullable()
    val outlierConfirmed = bool("outlier_confirmed").default(false)
    /** Se usa desde I4, con las consultas. */
    val consultationId = uuid("consultation_id").nullable()
    /** Sin FK: es autoría y queda aunque la cuenta se elimine (RN-CTA-08). */
    val authorAccountId = uuid("author_account_id")
    val authorRole = text("author_role")
    val syncVersion = long("sync_version")
    val deletedAt = timestamp("deleted_at").nullable()
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").nullable()

    override val primaryKey = PrimaryKey(id)
}
