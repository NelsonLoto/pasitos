package com.pasitos.backend.child

import com.pasitos.backend.common.businessRule
import com.pasitos.backend.common.invalidInput
import com.pasitos.backend.sync.syncUuid
import com.pasitos.shared.api.LENGTH_CM_DECIMALS
import com.pasitos.shared.api.WEIGHT_KG_DECIMALS
import com.pasitos.shared.api.child.*
import com.pasitos.shared.time.GESTATIONAL_WEEKS_RANGE
import com.pasitos.shared.time.TERM_GESTATIONAL_WEEKS
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/** Perfil de un niño ya validado y normalizado, listo para guardar. */
internal data class ChildData(
    val firstName: String,
    val lastName: String,
    val sex: Sex,
    val birthDate: LocalDate,
    val gestationalWeeks: Int,
    val gestationalWeeksUnknown: Boolean,
    val birthWeightKg: BigDecimal?,
    val birthLengthCm: BigDecimal?,
    val birthHeadCircumferenceCm: BigDecimal?,
    val avatarKey: String?,
    val allergies: String? = null,
    val relevantHistory: String? = null,
) {
    /** Mismos datos de alta: alergias y antecedentes no se cargan en el alta (RF-HIJ-01). */
    fun sameCreationAs(other: ChildData) = copy(allergies = null, relevantHistory = null) == other.copy(allergies = null, relevantHistory = null)

    override fun toString() = "ChildData([redacted])"
}

/**
 * Validaciones del perfil (12 · API, Hijos). Primero los errores de formato, todos juntos en un 400 con
 * el motivo de cada campo; RN-HIJ-01 va aparte porque es una regla de negocio (422).
 */
internal object ChildRules {
    fun create(request: CreateChildRequest): Pair<UUID, ChildData> {
        val checks = Checks()
        val id = syncUuid(request.id)
        if (id == null) checks.fail("id", "El identificador no es válido")
        val data = checks.profile(request.firstName, request.lastName, request.sex, request.birthDate, request.gestationalWeeks,
            request.birthWeightKg, request.birthLengthCm, request.birthHeadCircumferenceCm, request.avatarKey, null, null)
        if (!request.representationDeclared) {
            checks.fail("representationDeclared", "Tenés que declarar que sos madre, padre o representante legal de este niño o niña")
        }
        checks.throwIfAny()
        return id!! to data!!
    }

    fun update(request: UpdateChildRequest): ChildData {
        val checks = Checks()
        val data = checks.profile(request.firstName, request.lastName, request.sex, request.birthDate, request.gestationalWeeks,
            request.birthWeightKg, request.birthLengthCm, request.birthHeadCircumferenceCm, request.avatarKey,
            request.allergies, request.relevantHistory)
        checks.throwIfAny()
        return data!!
    }

    /** RN-HIJ-01, con "hoy" en hora argentina (ADR-26). Un niño que cumple 15 años hoy ya no entra. */
    fun requireBirthDateInRange(birthDate: LocalDate, today: LocalDate) {
        if (birthDate.isAfter(today)) throw businessRule("RN-HIJ-01", "La fecha de nacimiento no puede ser futura")
        if (!birthDate.isAfter(today.minusYears(15))) throw businessRule("RN-HIJ-01", "El niño o niña tiene que tener menos de 15 años")
    }
}

private class Checks {
    private val fields = linkedMapOf<String, String>()

    fun fail(field: String, message: String) { fields.putIfAbsent(field, message) }

    fun throwIfAny() { if (fields.isNotEmpty()) throw invalidInput(fields) }

    fun profile(
        firstName: String, lastName: String, sex: Sex, birthDate: String, gestationalWeeks: Int?,
        weightKg: Double?, lengthCm: Double?, headCm: Double?, avatarKey: String?, allergies: String?, history: String?,
    ): ChildData? {
        val first = name("firstName", firstName, "Ingresá el nombre")
        val last = name("lastName", lastName, "Ingresá el apellido")
        val birth = try { LocalDate.parse(birthDate) } catch (_: DateTimeParseException) { fail("birthDate", "Ingresá una fecha válida"); null }
        if (gestationalWeeks != null && gestationalWeeks !in GESTATIONAL_WEEKS_RANGE) {
            fail("gestationalWeeks", "Tiene que estar entre ${GESTATIONAL_WEEKS_RANGE.first} y ${GESTATIONAL_WEEKS_RANGE.last} semanas")
        }
        val weight = measure("birthWeightKg", weightKg, BIRTH_WEIGHT_KG_RANGE, WEIGHT_KG_DECIMALS, "el peso al nacer", "kg")
        val length = measure("birthLengthCm", lengthCm, BIRTH_LENGTH_CM_RANGE, LENGTH_CM_DECIMALS, "la longitud al nacer", "cm")
        val head = measure("birthHeadCircumferenceCm", headCm, BIRTH_HEAD_CIRCUMFERENCE_CM_RANGE, LENGTH_CM_DECIMALS, "el perímetro cefálico al nacer", "cm")
        if (avatarKey != null && avatarKey !in AVATAR_KEYS) fail("avatarKey", "Elegí uno de los avatares disponibles")
        val notes = note("allergies", allergies) to note("relevantHistory", history)
        if (fields.isNotEmpty() || birth == null) return null
        return ChildData(first, last, sex, birth, gestationalWeeks ?: TERM_GESTATIONAL_WEEKS, gestationalWeeks == null,
            weight, length, head, avatarKey, notes.first, notes.second)
    }

    private fun name(field: String, value: String, missing: String): String {
        val text = value.trim()
        when {
            text.isEmpty() -> fail(field, missing)
            textLength(text) > CHILD_NAME_MAX_LENGTH -> fail(field, "Máximo $CHILD_NAME_MAX_LENGTH caracteres")
            !storable(text, lineBreaks = false) -> fail(field, "Tiene caracteres que no se pueden guardar")
        }
        return text
    }

    /** Alergias y antecedentes: un texto vacío se guarda como nulo (RN-HIJ-10). */
    private fun note(field: String, value: String?): String? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        when {
            textLength(text) > CHILD_NOTE_MAX_LENGTH -> fail(field, "Máximo $CHILD_NOTE_MAX_LENGTH caracteres")
            !storable(text, lineBreaks = true) -> fail(field, "Tiene caracteres que no se pueden guardar")
        }
        return text
    }

    /** ⚕️ PVM-06: fuera del rango se rechaza para que el tutor revise el valor (RF-HIJ-01, CA4). */
    private fun measure(
        field: String, value: Double?, range: ClosedFloatingPointRange<Double>, decimals: Int, label: String, unit: String,
    ): BigDecimal? {
        if (value == null) return null
        val number = value.takeIf { it.isFinite() }?.let { BigDecimal(it.toString()) }
        return when {
            number == null || value !in range ->
                null.also { fail(field, "Revisá $label: tiene que estar entre ${decimal(range.start)} y ${decimal(range.endInclusive)} $unit") }
            number.stripTrailingZeros().scale() > decimals ->
                null.also { fail(field, if (decimals == 1) "Usá hasta 1 decimal" else "Usá hasta $decimals decimales") }
            else -> number.setScale(decimals, RoundingMode.UNNECESSARY)
        }
    }

    /**
     * Sin caracteres de control ni separadores de línea, que PostgreSQL rechaza (el carácter nulo) o que
     * rompen el informe PDF. Las notas admiten saltos de línea.
     */
    private fun storable(text: String, lineBreaks: Boolean) = text.codePoints().allMatch { point ->
        (lineBreaks && point == '\n'.code) || Character.getType(point).toByte() !in REJECTED_TYPES
    }

    private fun decimal(value: Double) = BigDecimal(value.toString()).stripTrailingZeros().toPlainString().replace('.', ',')

    companion object {
        private val REJECTED_TYPES = setOf(Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE)
    }
}
