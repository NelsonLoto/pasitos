package com.pasitos.backend.auth

import com.pasitos.backend.account.AccountsTable as A
import com.pasitos.backend.mail.AccountMail
import com.pasitos.shared.api.auth.EmailRequestResponse
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.Locale
import java.util.UUID

class InvalidEmailLink : RuntimeException("invalid_email_link")

class EmailLinkService(
    private val database: Database, private val mail: AccountMail,
    private val publicBaseUrl: String, private val clock: Clock, private val passwords: PasswordHasher,
    private val repository: EmailTokenRepository = EmailTokenRepository(),
) {
    private val random = SecureRandom()
    private val logger = LoggerFactory.getLogger(EmailLinkService::class.java)

    fun registration(accountId: UUID) { issue(accountId, VERIFY) }

    fun request(email: String, verification: Boolean): EmailRequestResponse {
        val account = transaction(database) {
            A.select(A.id, A.emailVerifiedAt).where { A.email eq email.trim().lowercase(Locale.ROOT) }
                .singleOrNull()?.takeIf { !verification || it[A.emailVerifiedAt] == null }?.get(A.id)
        }
        if (account != null) try { issue(account, if (verification) VERIFY else RESET) }
        catch (_: Exception) {
            // Misma respuesta aunque falle SMTP: no revelar si existe una cuenta.
            logger.error("No se pudo enviar un enlace de cuenta")
        }
        return EmailRequestResponse("Si el email está registrado, te enviamos un enlace")
    }

    private fun issue(accountId: UUID, purpose: String) {
        val bytes = ByteArray(32).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val recipient = transaction(database) {
            val account = A.selectAll().where { A.id eq accountId }.forUpdate().singleOrNull() ?: return@transaction null
            if (purpose == VERIFY && account[A.emailVerifiedAt] != null) return@transaction null
            repository.insert(accountId, purpose, hash(token), clock.instant().plus(if (purpose == VERIFY) Duration.ofHours(24) else Duration.ofMinutes(60)))
            account[A.email]
        } ?: return
        // Fuera de la transacción: no mantener bloqueos mientras responde SMTP.
        val page = if (purpose == VERIFY) "verify-email" else "reset-password"
        mail.send(recipient, "$publicBaseUrl/web/$page?token=$token", purpose == VERIFY)
    }

    fun verify(token: String) = transaction(database) {
        val candidate = valid(token, VERIFY, false)
        val account = A.selectAll().where { A.id eq candidate.accountId }.forUpdate().singleOrNull() ?: throw InvalidEmailLink()
        val row = valid(token, VERIFY, true)
        if (account[A.emailVerifiedAt] == null) A.update({ A.id eq row.accountId }) {
            it[emailVerifiedAt] = clock.instant(); it[updatedAt] = clock.instant()
        }
        repository.use(row.id, clock.instant())
    }

    fun checkReset(token: String) { transaction(database) { valid(token, RESET, false) } }

    fun reset(token: String, password: String) {
        validatePassword(password)
        val encoded = passwords.hash(password)
        transaction(database) {
            val candidate = valid(token, RESET, false)
            A.select(A.id).where { A.id eq candidate.accountId }.forUpdate().singleOrNull() ?: throw InvalidEmailLink()
            val row = valid(token, RESET, true)
            A.update({ A.id eq row.accountId }) { it[passwordHash] = encoded; it[updatedAt] = clock.instant() }
            SessionsTable.deleteWhere { SessionsTable.accountId eq row.accountId }
            repository.useAll(row.accountId, RESET, clock.instant())
        }
    }

    private fun valid(token: String, purpose: String, lock: Boolean): EmailTokenRow {
        if (!token.matches(Regex("[A-Za-z0-9_-]{43}"))) throw InvalidEmailLink()
        return repository.find(hash(token), purpose, lock)?.takeIf {
            it.usedAt == null && it.expiresAt.isAfter(clock.instant())
        } ?: throw InvalidEmailLink()
    }
    private fun hash(token: String) = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(StandardCharsets.UTF_8))
    companion object { const val VERIFY = "VERIFY_EMAIL"; const val RESET = "RESET_PASSWORD" }
}

internal fun validatePassword(password: String) {
    if (password.codePointCount(0, password.length) < 8 || !password.any(Char::isLetter) || !password.any(Char::isDigit)) {
        throw AuthFailure(com.pasitos.shared.api.ErrorCode.INVALID_INPUT, "Revisá los datos ingresados",
            mapOf("password" to "La contraseña debe tener al menos 8 caracteres, una letra y un número"))
    }
}
