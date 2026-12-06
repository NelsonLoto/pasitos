package com.pasitos.backend

import com.pasitos.backend.auth.EmailLinkService
import com.pasitos.backend.auth.PasswordHasher
import com.pasitos.backend.mail.AccountMail
import org.jetbrains.exposed.sql.Database
import java.time.Clock

/** Las suites de sesiones/hijos/sync aíslan SMTP; EmailIntegrationTest verifica el envío real. */
internal fun testEmailLinks(database: Database, clock: Clock) = EmailLinkService(
    database, AccountMail { _, _, _ -> }, "https://synthetic.example.test", clock, PasswordHasher(),
)
