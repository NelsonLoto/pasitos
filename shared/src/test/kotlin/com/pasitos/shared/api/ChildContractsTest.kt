package com.pasitos.shared.api

import com.pasitos.shared.api.child.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ChildContractsTest {
    private val create = CreateChildRequest(
        id = "00000000-0000-4000-8000-000000000001", firstName = "Nombre", lastName = "Apellido",
        sex = Sex.FEMALE, birthDate = "2026-06-15", gestationalWeeks = null, birthWeightKg = 3.25,
        avatarKey = "rabbit", representationDeclared = true,
    )

    @Test fun `RF-HIJ-01 CA5 el alta envia No lo se como null explicito`() {
        val json = Json.parseToJsonElement(Json.encodeToString(create)).jsonObject
        assertEquals(JsonNull, json["gestationalWeeks"])
        assertEquals(create, Json.decodeFromString<CreateChildRequest>(json.toString()))
    }

    @Test fun `RF-HIJ-02 la edicion y el perfil viajan completos`() {
        val update = UpdateChildRequest("Nombre", "Apellido", Sex.MALE, "2026-06-15", 36, allergies = "Sintética")
        assertEquals(update, Json.decodeFromString<UpdateChildRequest>(Json.encodeToString(update)))
        val child = ChildResponse(create.id, "Nombre", "Apellido", Sex.FEMALE, "2026-06-15", 40, true,
            3.25, null, null, "Sintética", null, "rabbit", ChildStatus.ACTIVE)
        assertEquals(child, Json.decodeFromString<ChildResponse>(Json.encodeToString(child)))
    }

    @Test fun `RNF-PRI-03 los contratos del nino no exponen datos personales en toString`() {
        val update = UpdateChildRequest("Nombre", "Apellido", Sex.MALE, "2026-06-15", 36,
            allergies = "Alergia sintética", relevantHistory = "Antecedente sintético")
        val child = ChildResponse(create.id, "Nombre", "Apellido", Sex.FEMALE, "2026-06-15", 40, true,
            null, null, null, "Alergia sintética", "Antecedente sintético", null, ChildStatus.ACTIVE)
        val logs = listOf(create, update, child).joinToString()
        for (sensitive in listOf("Nombre", "Apellido", "2026-06-15", "Alergia sintética", "Antecedente sintético")) {
            assertFalse(logs.contains(sensitive), sensitive)
        }
    }

    @Test fun `RN-HIJ-11 las claves de avatar no cambian ni se repiten`() {
        assertEquals(listOf("rabbit", "bird", "bee", "paw", "flower", "tree", "sun", "star"), AVATAR_KEYS)
        assertEquals(AVATAR_KEYS.size, AVATAR_KEYS.toSet().size)
    }

    @Test fun `RF-HIJ-09 el DELETE espera lo que mostro la vista previa`() {
        assertEquals(ChildDeletionExpectation.DELETE, ChildDeletionExpectation.of(DeletionPreviewResponse(onlyGuardian = true)))
        assertEquals(ChildDeletionExpectation.LEAVE, ChildDeletionExpectation.of(DeletionPreviewResponse(onlyGuardian = false)))
        assertEquals(ChildDeletionExpectation.LEAVE, ChildDeletionExpectation.fromWireName("leave"))
        assertNull(ChildDeletionExpectation.fromWireName("DELETE"))
        assertNull(ChildDeletionExpectation.fromWireName(null))
    }

    @Test fun `I1-B4 una fila de tutoria lleva solo ids rol y borrado`() {
        val row = GuardianshipRow(create.id, "00000000-0000-4000-8000-000000000002", GuardianshipRole.SECONDARY, deleted = true)
        val json = Json.parseToJsonElement(Json.encodeToString(row)).jsonObject
        assertEquals(setOf("childId", "accountId", "role", "deleted"), json.keys)
        assertEquals("SECONDARY", json.getValue("role").jsonPrimitive.content)
        assertEquals(true, json.getValue("deleted").jsonPrimitive.boolean)
    }

    @Test fun `RN-HIJ-10 el largo de un texto se cuenta como en PostgreSQL`() {
        assertEquals(5, textLength("Luz 🙂"))
        assertEquals(6, "Luz 🙂".length)
        assertEquals(CHILD_NOTE_MAX_LENGTH, textLength("🙂".repeat(CHILD_NOTE_MAX_LENGTH)))
    }
}
