package com.pasitos.shared.time

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class ArgentinaTimeTest {
    private fun at(instant: String, zone: ZoneId = ZoneOffset.UTC) = Clock.fixed(Instant.parse(instant), zone)

    @Test fun `ADR-26 el dia cambia a la medianoche de Argentina y no a la de UTC`() {
        assertEquals(LocalDate.of(2026, 11, 17), argentinaToday(at("2026-11-18T02:59:59Z")))
        assertEquals(LocalDate.of(2026, 11, 18), argentinaToday(at("2026-11-18T03:00:00Z")))
    }

    @Test fun `ADR-26 no depende de la zona del reloj que recibe`() {
        val tokyo = at("2026-11-18T02:59:59Z", ZoneId.of("Asia/Tokyo"))
        assertEquals(LocalDate.of(2026, 11, 17), argentinaToday(tokyo))
        // Un reloj de prueba que ignora withZone y queda en UTC.
        val ignoresZone = object : Clock() {
            override fun instant(): Instant = Instant.parse("2026-11-18T02:59:59Z")
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
        }
        assertEquals(LocalDate.of(2026, 11, 17), argentinaToday(ignoresZone))
    }
}
