package com.pasitos.shared.api

import com.pasitos.shared.api.auth.GoogleAuthRequest
import kotlinx.serialization.json.Json
import kotlin.test.*

class GoogleAuthRequestTest {
    @Test fun googleContract() {
        val first = Json.decodeFromString<GoogleAuthRequest>("""{"idToken":"synthetic-private-token"}""")
        assertFalse(first.acceptTerms); assertNull(first.firstName); assertNull(first.lastName)
        val complete = first.copy(acceptTerms = true, firstName = "Prueba", lastName = "Sintética")
        assertEquals(complete, Json.decodeFromString<GoogleAuthRequest>(Json.encodeToString(complete)))
        assertFalse(complete.toString().contains("synthetic-private-token"))
        assertFalse(complete.toString().contains("Prueba"))
        for (code in listOf(ErrorCode.INVALID_GOOGLE_TOKEN, ErrorCode.GOOGLE_UNAVAILABLE)) {
            assertEquals(code, Json.decodeFromString<ErrorCode>(Json.encodeToString(code)))
        }
    }
}
