package com.pasitos.shared.api

import com.pasitos.shared.api.measurement.*
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MeasurementRulesTest {
    private val birth = LocalDate.parse("2026-01-10")
    private val today = LocalDate.parse("2026-12-04")
    private val valid = MeasurementData(
        id = "00000000-0000-4000-8000-000000000001", childId = "00000000-0000-4000-8000-000000000002",
        measuredOn = "2026-06-10", weightKg = 7.25, lengthCm = 65.5, lengthPosition = LengthPosition.LYING,
        headCircumferenceCm = 42.0,
    )

    private fun problems(data: MeasurementData, birthDate: LocalDate = birth) = measurementProblems(data, birthDate, today)
    private fun fields(data: MeasurementData, birthDate: LocalDate = birth) = problems(data, birthDate).map { it.field }

    @Test fun `RF-CRE-01 una medicion valida no tiene problemas`() {
        assertTrue(problems(valid).isEmpty())
        assertTrue(problems(valid.copy(lengthCm = null, lengthPosition = null, headCircumferenceCm = null)).isEmpty())
        assertTrue(problems(valid.copy(weightKg = null, headCircumferenceCm = null)).isEmpty())
        assertTrue(problems(valid.copy(weightKg = null, lengthCm = null, lengthPosition = null)).isEmpty())
    }

    @Test fun `RF-CRE-01 CA2 la fecha va del nacimiento a hoy en Argentina inclusive`() {
        assertTrue(problems(valid.copy(measuredOn = "2026-01-10")).isEmpty())
        assertTrue(problems(valid.copy(measuredOn = "2026-12-04")).isEmpty())
        assertEquals(listOf(MeasurementProblem(MeasurementField.MEASURED_ON, "La fecha no puede ser anterior al nacimiento")),
            problems(valid.copy(measuredOn = "2026-01-09")))
        assertEquals(listOf(MeasurementProblem(MeasurementField.MEASURED_ON, "La fecha no puede ser posterior a hoy")),
            problems(valid.copy(measuredOn = "2026-12-05")))
        for (invalid in listOf("", "10/06/2026", "2026-6-10", "2026-02-30", "hoy")) {
            assertEquals(listOf(MeasurementProblem(MeasurementField.MEASURED_ON, "Ingresá una fecha válida")),
                problems(valid.copy(measuredOn = invalid)), invalid)
        }
    }

    @Test fun `RF-CRE-01 hace falta al menos un valor`() {
        val empty = valid.copy(weightKg = null, lengthCm = null, lengthPosition = null, headCircumferenceCm = null)
        assertEquals(listOf(MeasurementProblem(null, "Cargá al menos el peso, la longitud o talla, o el perímetro cefálico")), problems(empty))
    }

    @Test fun `RN-CRE-11 PVM-06 los rangos absolutos incluyen sus extremos`() {
        for ((weight, length, head) in listOf(Triple(0.3, 25.0, 18.0), Triple(200.0, 62.0, 70.0))) {
            assertTrue(problems(valid.copy(weightKg = weight, lengthCm = length, headCircumferenceCm = head)).isEmpty())
        }
        assertTrue(problems(valid.copy(lengthCm = 220.0, lengthPosition = LengthPosition.STANDING)).isEmpty())
        val outside = valid.copy(weightKg = 200.001, lengthCm = 24.9, headCircumferenceCm = 70.1)
        assertEquals(listOf(
            MeasurementProblem(MeasurementField.WEIGHT, "Revisá el peso: tiene que estar entre 0,3 y 200 kg"),
            MeasurementProblem(MeasurementField.LENGTH, "Revisá la longitud o talla: tiene que estar entre 25 y 220 cm"),
            MeasurementProblem(MeasurementField.HEAD_CIRCUMFERENCE, "Revisá el perímetro cefálico: tiene que estar entre 18 y 70 cm"),
        ), problems(outside))
        assertEquals(listOf(MeasurementField.WEIGHT), fields(valid.copy(weightKg = 0.299)))
        assertEquals(listOf(MeasurementField.LENGTH), fields(valid.copy(lengthCm = 220.1)))
        assertEquals(listOf(MeasurementField.HEAD_CIRCUMFERENCE), fields(valid.copy(headCircumferenceCm = 17.9)))
    }

    @Test fun `RN-CRE-11 un error de unidad o un valor no finito se rechaza sin repetir el valor`() {
        for (weight in listOf(7250.0, Double.NaN, Double.POSITIVE_INFINITY, -7.25, 0.0)) {
            val found = problems(valid.copy(weightKg = weight))
            assertEquals(listOf(MeasurementField.WEIGHT), found.map { it.field }, weight.toString())
            assertFalse(found.single().message.contains("7250"))
        }
        assertEquals(listOf(MeasurementField.LENGTH), fields(valid.copy(lengthCm = 0.655)))
        assertEquals(listOf(MeasurementField.LENGTH), fields(valid.copy(lengthCm = 655.0)))
    }

    @Test fun `12 API el peso admite 3 decimales y los centimetros 1`() {
        assertTrue(problems(valid.copy(weightKg = 7.255, lengthCm = 65.5, headCircumferenceCm = 42.5)).isEmpty())
        assertEquals(listOf(
            MeasurementProblem(MeasurementField.WEIGHT, "Revisá el peso: usá hasta 3 decimales"),
            MeasurementProblem(MeasurementField.LENGTH, "Revisá la longitud o talla: usá hasta 1 decimal"),
            MeasurementProblem(MeasurementField.HEAD_CIRCUMFERENCE, "Revisá el perímetro cefálico: usá hasta 1 decimal"),
        ), problems(valid.copy(weightKg = 7.2505, lengthCm = 65.55, headCircumferenceCm = 42.25)))
    }

    @Test fun `RN-CRE-03 la longitud y la forma de medicion van juntas`() {
        assertEquals(listOf(MeasurementProblem(MeasurementField.LENGTH_POSITION, "Indicá si la longitud o talla se midió acostado o de pie")),
            problems(valid.copy(lengthPosition = null)))
        assertEquals(listOf(MeasurementProblem(MeasurementField.LENGTH_POSITION, "La forma de medición va solo con la longitud o talla")),
            problems(valid.copy(lengthCm = null)))
        assertTrue(problems(valid.copy(lengthPosition = LengthPosition.STANDING)).isEmpty())
    }

    @Test fun `RN-CRE-01 y RN-CRE-03 desde los 5 anos cumplidos solo de pie y sin perimetro cefalico`() {
        val olderBirth = LocalDate.parse("2021-12-04")
        val dayBefore = valid.copy(measuredOn = "2026-12-03", lengthCm = 110.0)
        assertTrue(problems(dayBefore, olderBirth).isEmpty())
        val fifthBirthday = dayBefore.copy(measuredOn = "2026-12-04")
        assertEquals(listOf(
            MeasurementProblem(MeasurementField.LENGTH_POSITION, "Desde los 5 años la talla se mide de pie"),
            MeasurementProblem(MeasurementField.HEAD_CIRCUMFERENCE, "Desde los 5 años no se registra el perímetro cefálico"),
        ), problems(fifthBirthday, olderBirth))
        assertTrue(problems(fifthBirthday.copy(lengthPosition = LengthPosition.STANDING, headCircumferenceCm = null), olderBirth).isEmpty())
        // Antes de los 5 años se acepta cualquier forma: el cálculo de I2 ajusta los 0,7 cm.
        assertTrue(problems(valid.copy(lengthPosition = LengthPosition.STANDING)).isEmpty())
    }

    @Test fun `RN-HIJ-04 los 5 anos de un nacido el 29 de febrero se cumplen el 28`() {
        val leapBirth = LocalDate.parse("2020-02-29")
        val data = valid.copy(measuredOn = "2025-02-28", lengthCm = 108.0, headCircumferenceCm = null)
        assertEquals(listOf(MeasurementField.LENGTH_POSITION), fields(data, leapBirth))
        assertTrue(problems(data.copy(measuredOn = "2025-02-27"), leapBirth).isEmpty())
    }

    @Test fun `RF-CRE-01 con fecha invalida no se evaluan las reglas por edad y la fecha va primero`() {
        val data = valid.copy(measuredOn = "mañana", weightKg = 0.0)
        assertEquals(listOf(MeasurementField.MEASURED_ON, MeasurementField.WEIGHT), fields(data))
    }
}
