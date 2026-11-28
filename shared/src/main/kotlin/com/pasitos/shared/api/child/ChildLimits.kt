package com.pasitos.shared.api.child

// Límites del perfil de un niño. La app y el backend usan los mismos valores.

/** Nombre y apellido, cada uno (SUP-24, valor propuesto). */
const val CHILD_NAME_MAX_LENGTH: Int = 80

/** Alergias y antecedentes relevantes, cada uno (RN-HIJ-10). */
const val CHILD_NOTE_MAX_LENGTH: Int = 280

// ⚕️ PVM-06: rangos de las medidas al nacer, provisorios hasta que los validen los pediatras. Cubren de
// 22 a 42 semanas de gestación con margen. En I1 son los únicos límites de plausibilidad (RN-CRE-11,
// RF-HIJ-01 CA4): un valor fuera de rango se rechaza para que el tutor lo revise.

val BIRTH_WEIGHT_KG_RANGE: ClosedFloatingPointRange<Double> = 0.3..6.5
val BIRTH_LENGTH_CM_RANGE: ClosedFloatingPointRange<Double> = 25.0..62.0
val BIRTH_HEAD_CIRCUMFERENCE_CM_RANGE: ClosedFloatingPointRange<Double> = 18.0..42.0

/** Decimales del peso en kg (12 · API, Convenciones). */
const val WEIGHT_KG_DECIMALS: Int = 3

/** Decimales de la longitud y el perímetro cefálico en cm (12 · API, Convenciones). */
const val LENGTH_CM_DECIMALS: Int = 1

/**
 * Largo de un texto contado como lo hace PostgreSQL (`char_length`): un emoji cuenta 1, no 2 como en
 * [String.length]. Así el contador de la app, el backend y la base coinciden.
 */
fun textLength(text: String): Int = text.codePointCount(0, text.length)
