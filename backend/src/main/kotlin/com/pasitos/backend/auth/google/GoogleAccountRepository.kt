package com.pasitos.backend.auth.google

import com.pasitos.backend.account.AccountsTable as A
import com.pasitos.backend.auth.SessionsTable as S
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import java.time.Instant
import java.util.UUID

internal data class GoogleAccount(val id: UUID, val subject: String?, val verified: Boolean)

/** Consultas bajo la transacción del servicio; las cuentas encontradas quedan bloqueadas. */
class GoogleAccountRepository {
    internal fun bySubject(subject: String) = find(A.googleSubject eq subject)
    internal fun byEmail(email: String) = find(A.email eq email)
    private fun find(condition: Op<Boolean>): GoogleAccount? = A.selectAll().where { condition }.forUpdate().singleOrNull()?.let {
        GoogleAccount(it[A.id], it[A.googleSubject], it[A.emailVerifiedAt] != null)
    }
    internal fun create(identity: GoogleIdentity, first: String, last: String, now: Instant): UUID = UUID.randomUUID().also { id ->
        A.insert {
            it[A.id] = id; it[email] = identity.email; it[emailVerifiedAt] = now; it[googleSubject] = identity.subject
            it[firstName] = first; it[lastName] = last; it[isGuardian] = true; it[lastMode] = "GUARDIAN"
        }
    }
    internal fun associate(account: GoogleAccount, subject: String, now: Instant) {
        A.update({ A.id eq account.id }) {
            it[googleSubject] = subject; it[updatedAt] = now
            if (!account.verified) { it[emailVerifiedAt] = now; it[passwordHash] = null }
        }
        if (!account.verified) S.deleteWhere { S.accountId eq account.id }
    }
}
