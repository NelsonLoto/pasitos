package com.pasitos.backend.auth.google

import com.pasitos.backend.auth.*
import com.pasitos.shared.api.ErrorCode
import com.pasitos.shared.api.auth.*
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.Clock
import java.util.UUID

class GoogleAuthService(
    private val database: Database, private val config: AuthConfig, private val tokens: AuthTokens,
    private val verifier: GoogleTokenVerifier, private val clock: Clock,
    private val accounts: GoogleAccountRepository = GoogleAccountRepository(),
    private val sessions: AuthRepository = AuthRepository(),
) {
    fun login(request: GoogleAuthRequest): AuthResponse {
        // La red y la firma se resuelven antes de abrir la transacción.
        val identity = verifier.verify(request.idToken)
        return transaction(database) {
            val existing = accounts.bySubject(identity.subject)
            val accountId = if (existing != null) existing.id else {
                val byEmail = accounts.byEmail(identity.email)
                if (byEmail != null) {
                    if (byEmail.subject != null && byEmail.subject != identity.subject) {
                        throw AuthFailure(ErrorCode.EMAIL_ALREADY_IN_USE, "El email ya está asociado a otra cuenta de Google")
                    }
                    accounts.associate(byEmail, identity.subject, clock.instant())
                    byEmail.id
                } else {
                    if (!request.acceptTerms) throw AuthFailure(ErrorCode.TERMS_REQUIRED, "Debés aceptar los términos vigentes y la política de privacidad")
                    val fields = buildMap {
                        if (request.firstName.isNullOrBlank()) put("firstName", "Ingresá tu nombre")
                        if (request.lastName.isNullOrBlank()) put("lastName", "Ingresá tu apellido")
                    }
                    if (fields.isNotEmpty()) throw AuthFailure(ErrorCode.INVALID_INPUT, "Revisá los datos ingresados", fields)
                    accounts.create(identity, request.firstName!!.trim(), request.lastName!!.trim(), clock.instant()).also {
                        sessions.consent(it, config.termsVersion, clock.instant())
                    }
                }
            }
            openSession(accountId, request.deviceLabel)
        }
    }

    /** Usa la misma tabla, hashes y vencimientos que el login con contraseña. */
    private fun openSession(accountId: UUID, label: String?): AuthResponse {
        val sessionId = UUID.randomUUID()
        val refresh = tokens.refresh()
        sessions.insertSession(sessionId, accountId, tokens.hash(refresh), label, clock.instant())
        val (access, expires) = tokens.access(accountId, sessionId)
        return AuthResponse(sessions.account(accountId, config.termsVersion)!!, access, refresh, expires.toString())
    }
}
