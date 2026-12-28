package com.pasitos.backend

import com.pasitos.backend.mail.MailConfig
import org.junit.jupiter.api.Test
import kotlin.test.*

class MailConfigTest {
    @Test fun `local usa Mailpit y staging exige configuracion HTTPS y TLS`() {
        val local = MailConfig.from(emptyMap(), false)
        assertEquals(1025, local.port); assertFalse(local.startTls)
        assertFailsWith<IllegalStateException> { MailConfig.from(emptyMap(), true) }
        val values = mapOf("SMTP_HOST" to "smtp.example.test", "SMTP_PORT" to "587", "MAIL_FROM" to "sender@example.test",
            "PUBLIC_BASE_URL" to "https://api.example.test", "SMTP_USER" to "user", "SMTP_PASSWORD" to "synthetic-secret")
        val staging = MailConfig.from(values, true)
        assertTrue(staging.startTls); assertFalse(staging.toString().contains("synthetic-secret"))
        assertFailsWith<IllegalArgumentException> { MailConfig.from(values + ("PUBLIC_BASE_URL" to "http://example.test"), true) }
        assertFailsWith<IllegalArgumentException> { MailConfig.from(values - "SMTP_PASSWORD", true) }
        for (url in listOf("https://user:password@example.test", "https://example.test?token=private", "https://example.test/path", "https://example.test#fragment")) {
            assertFailsWith<IllegalArgumentException> { MailConfig.from(values + ("PUBLIC_BASE_URL" to url), true) }
        }
    }
}
