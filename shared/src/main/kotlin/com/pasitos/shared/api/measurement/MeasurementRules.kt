package com.pasitos.shared.api.measurement

import com.pasitos.shared.api.LENGTH_CM_DECIMALS
import com.pasitos.shared.api.WEIGHT_KG_DECIMALS
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** Campo del formulario al que corresponde un [MeasurementProblem]. */
enum class MeasurementField { MEASURED_ON, WEIGHT, LENGTH, LENGTH_POSITION, HEAD_CIRCUMFERENCE }

/**
 * Un motivo por el que no se puede guardar una medición. [field] es nulo cuando no corresponde a un
 * campo (falta cargar algún valor). [message] está en español, listo para mostrar, y nunca contiene el
 * valor ingresado.
 */
data class MeasurementProblem(val field: MeasurementField?, val message: String)

/**
 * Validación de una medición antes de guardarla (RF-CRE-01, RN-CRE-01, RN-CRE-03, RN-CRE-11). La app la
 * aplica antes de enviar y el backend otra vez al recibir, así los dos rechazan lo mismo con el mismo
 * texto. Devuelve los problemas en este orden: fecha, al menos un valor, rangos y decimales, forma de
 * medición y reglas por edad. Una lista vacía significa que la medición se puede guardar.
 *
 * [today] es "hoy" en Argentina (`argentinaToday`): shared no lee el reloj. La edad se cuenta por
 * calendario, como un cumpleaños (RN-HIJ-04).
 */
fun measurementProblems(data: MeasurementData, birthDate: LocalDate, today: LocalDate): List<MeasurementProblem> {
    val problems = mutableListOf<MeasurementProblem>()
    fun fail(field: MeasurementField?, message: String) { problems += MeasurementProblem(field, message) }

    val date = try { LocalDate.parse(data.measuredOn) } catch (_: DateTimeParseException) { null }
    when {
        date == null -> fail(MeasurementField.MEASURED_ON, "Ingresá una fecha válida")
        date.isBefore(birthDate) -> fail(MeasurementField.MEASURED_ON, "La fecha no puede ser anterior al nacimiento")
        date.isAfter(today) -> fail(MeasurementField.MEASURED_ON, "La fecha no puede ser posterior a hoy")
    }

    if (data.weightKg == null && data.lengthCm == null && data.headCircumferenceCm == null) {
        fail(null, "Cargá al menos el peso, la longitud o talla, o el perímetro cefálico")
    }
    measureProblem(data.weightKg, MEASUREMENT_WEIGHT_KG_RANGE, WEIGHT_KG_DECIMALS, "el peso", "kg")
        ?.let { fail(MeasurementField.WEIGHT, it) }
    measureProblem(data.lengthCm, MEASUREMENT_LENGTH_CM_RANGE, LENGTH_CM_DECIMALS, "la longitud o talla", "cm")
        ?.let { fail(MeasurementField.LENGTH, it) }
    measureProblem(data.headCircumferenceCm, MEASUREMENT_HEAD_CIRCUMFERENCE_CM_RANGE, LENGTH_CM_DECIMALS, "el perímetro cefálico", "cm")
        ?.let { fail(MeasurementField.HEAD_CIRCUMFERENCE, it) }

    if (data.lengthCm != null && data.lengthPosition == null) {
        fail(MeasurementField.LENGTH_POSITION, "Indicá si la longitud o talla se midió acostado o de pie")
    }
    if (data.lengthCm == null && data.lengthPosition != null) {
        fail(MeasurementField.LENGTH_POSITION, "La forma de medición va solo con la longitud o talla")
    }

    if (date != null) {
        if (data.lengthPosition == LengthPosition.LYING && !date.isBefore(birthDate.plusYears(STANDING_ONLY_FROM_AGE_YEARS.toLong()))) {
            fail(MeasurementField.LENGTH_POSITION, "Desde los $STANDING_ONLY_FROM_AGE_YEARS años la talla se mide de pie")
        }
        if (data.headCircumferenceCm != null && !date.isBefore(birthDate.plusYears(HEAD_CIRCUMFERENCE_UNTIL_AGE_YEARS.toLong()))) {
            fail(MeasurementField.HEAD_CIRCUMFERENCE, "Desde los $HEAD_CIRCUMFERENCE_UNTIL_AGE_YEARS años no se registra el perímetro cefálico")
        }
    }
    return problems
}

/** Rango y decimales de un valor opcional. Nulo si está bien o si no se cargó. */
private fun measureProblem(
    value: Double?, range: ClosedFloatingPointRange<Double>, decimals: Int, label: String, unit: String,
): String? = when {
    value == null -> null
    !value.isFinite() || value !in range ->
        "Revisá $label: tiene que estar entre ${decimalText(range.start)} y ${decimalText(range.endInclusive)} $unit"
    BigDecimal(value.toString()).stripTrailingZeros().scale() > decimals ->
        "Revisá $label: usá hasta $decimals ${if (decimals == 1) "decimal" else "decimales"}"
    else -> null
}

/** 0.3 → "0,3"; 200.0 → "200". */
private fun decimalText(value: Double) = BigDecimal(value.toString()).stripTrailingZeros().toPlainString().replace('.', ',')
