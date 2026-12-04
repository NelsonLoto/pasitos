package com.pasitos.shared.api.measurement

// ⚕️ PVM-06: rangos absolutos de entrada de una medición (RN-CRE-11), provisorios hasta que los validen
// los pediatras. Son amplios a propósito: atajan errores de unidad (gramos en vez de kg, metros o
// milímetros en vez de cm) sin rechazar casos reales extremos de 0 a 15 años. Un valor fuera de rango
// se rechaza; los valores raros para la edad los detecta el puntaje Z desde I2, que pide confirmación.
// Desde I2 estos son los valores iniciales de la configuración de plausibilidad.

val MEASUREMENT_WEIGHT_KG_RANGE: ClosedFloatingPointRange<Double> = 0.3..200.0
val MEASUREMENT_LENGTH_CM_RANGE: ClosedFloatingPointRange<Double> = 25.0..220.0
val MEASUREMENT_HEAD_CIRCUMFERENCE_CM_RANGE: ClosedFloatingPointRange<Double> = 18.0..70.0

/** RN-CRE-03: desde los 5 años cumplidos a la fecha de la medición, la talla solo se mide de pie. */
const val STANDING_ONLY_FROM_AGE_YEARS: Int = 5

/** RN-CRE-01: desde los 5 años cumplidos a la fecha de la medición, no se registra perímetro cefálico. */
const val HEAD_CIRCUMFERENCE_UNTIL_AGE_YEARS: Int = 5
