package com.pasitos.shared.api

import com.pasitos.shared.api.auth.*
import kotlinx.serialization.json.Json
import kotlin.test.*

class EmailContractsTest {
    @Test fun emailContracts() {
        val request = EmailRequest("synthetic@example.test")
        assertEquals(request, Json.decodeFromString<EmailRequest>(Json.encodeToString(request)))
        assertFalse(request.toString().contains(request.email))
        val error = ErrorResponse(ErrorCode.EMAIL_NOT_VERIFIED, "Verificá tu email")
        assertEquals(error, Json.decodeFromString<ErrorResponse>(Json.encodeToString(error)))
        assertTrue(Json.encodeToString(error).contains("email_not_verified"))
    }
}
