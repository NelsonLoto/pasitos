package com.pasitos.shared.api

import com.pasitos.shared.api.measurement.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class MeasurementContractsTest {
    private val row = MeasurementRow(
        id = "00000000-0000-4000-8000-000000000001", childId = "00000000-0000-4000-8000-000000000002",
        measuredOn = "2026-10-14", weightKg = 7.31, lengthCm = 65.5, lengthPosition = LengthPosition.LYING,
        headCircumferenceCm = null, outlierConfirmed = false,
        authorAccountId = "00000000-0000-4000-8000-000000000003", authorRole = AuthorRole.GUARDIAN, deleted = false,
    )

    @Test fun `14 Sincronizacion la fila viaja completa con nulos explicitos`() {
        val json = Json.parseToJsonElement(Json.encodeToString(row)).jsonObject
        assertEquals(setOf("id", "childId", "measuredOn", "weightKg", "lengthCm", "lengthPosition", "headCircumferenceCm",
            "outlierConfirmed", "authorAccountId", "authorRole", "deleted"), json.keys)
        assertEquals(JsonNull, json["headCircumferenceCm"])
        assertEquals("LYING", json.getValue("lengthPosition").jsonPrimitive.content)
        assertEquals("GUARDIAN", json.getValue("authorRole").jsonPrimitive.content)
        assertEquals(row, Json.decodeFromString<MeasurementRow>(json.toString()))
    }

    @Test fun `ADR-28 la app puede reenviar la fila recibida y el autor no se lee`() {
        val lenient = Json { ignoreUnknownKeys = true }
        val data = lenient.decodeFromString<MeasurementData>(Json.encodeToString(row))
        assertEquals(MeasurementData(row.id, row.childId, row.measuredOn, 7.31, 65.5, LengthPosition.LYING, null, false), data)
        val minimal = Json.decodeFromString<MeasurementData>("""{"id":"a","childId":"b","measuredOn":"2026-10-14","weightKg":7.31}""")
        assertEquals(MeasurementData("a", "b", "2026-10-14", weightKg = 7.31), minimal)
    }

    @Test fun `RNF-PRI-03 los contratos de mediciones no exponen datos en toString`() {
        val data = MeasurementData(row.id, row.childId, "2026-10-14", weightKg = 7.31)
        val logs = listOf(row, data).joinToString()
        for (sensitive in listOf("2026-10-14", "7.31", "65.5", row.childId, row.authorAccountId)) {
            assertFalse(logs.contains(sensitive), sensitive)
        }
    }

    @Test fun `14 Sincronizacion nombres de la entidad y codigo de medicion borrada`() {
        assertEquals("MEASUREMENT", MeasurementSync.ENTITY)
        assertEquals("measurements", MeasurementSync.COLLECTION)
        assertEquals("measurement_not_found", ErrorCode.MEASUREMENT_NOT_FOUND.wireName)
        assertEquals(3, WEIGHT_KG_DECIMALS); assertEquals(1, LENGTH_CM_DECIMALS)
    }
}
