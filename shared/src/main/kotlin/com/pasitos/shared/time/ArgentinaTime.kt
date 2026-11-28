package com.pasitos.shared.time

import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** Zona de las fechas del calendario: nacimiento, medición, aplicación de una dosis (ADR-26). */
val ARGENTINA_ZONE: ZoneId = ZoneId.of("America/Argentina/Buenos_Aires")

/**
 * "Hoy" en Argentina según [clock], sin importar la zona del teléfono o del servidor (ADR-26).
 *
 * No tiene un reloj por defecto: shared no lee el reloj del sistema (10 · Módulo compartido §1). El
 * backend le pasa el suyo y las pruebas uno fijo. Usa solo el instante del reloj, así un reloj de prueba
 * que no implementa bien withZone no cambia el resultado.
 */
fun argentinaToday(clock: Clock): LocalDate = LocalDate.ofInstant(clock.instant(), ARGENTINA_ZONE)
