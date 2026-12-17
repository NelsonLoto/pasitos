package com.pasitos.backend

import com.pasitos.backend.auth.google.GoogleAuthConfig
import com.pasitos.backend.common.AppConfig
import org.junit.jupiter.api.Test
import kotlin.test.*

class GoogleAuthConfigTest {
    private val values = mapOf("DB_HOST" to "localhost", "DB_NAME" to "synthetic", "DB_USER" to "synthetic",
        "DB_PASSWORD" to "synthetic", "JWT_SECRET" to "synthetic-signing-key-".repeat(4))
    @Test fun `I1-B2 cliente web por defecto y reemplazo explicito sin aceptar listas ni vacios`() {
        assertEquals(GoogleAuthConfig.DEFAULT_CLIENT_ID, AppConfig.from(values).google.clientId)
        assertEquals(TestGoogle.CLIENT, AppConfig.from(values + ("GOOGLE_CLIENT_ID" to TestGoogle.CLIENT)).google.clientId)
        for (invalid in listOf("", " ", "first,second", "https://example.test/client")) {
            assertFailsWith<IllegalArgumentException> { AppConfig.from(values + ("GOOGLE_CLIENT_ID" to invalid)) }
        }
    }
}
