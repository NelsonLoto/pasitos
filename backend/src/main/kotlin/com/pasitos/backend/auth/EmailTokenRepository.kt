package com.pasitos.backend.auth

import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.javatime.CurrentTimestamp
import org.jetbrains.exposed.sql.javatime.timestamp
import java.time.Instant
import java.util.UUID

object EmailTokensTable : Table("email_tokens") {
    val id = uuid("id"); val accountId = uuid("account_id"); val purpose = text("purpose")
    val tokenHash = binary("token_hash", SHA256_BYTES)
    val newEmail = text("new_email").nullable()
    val expiresAt = timestamp("expires_at"); val usedAt = timestamp("used_at").nullable()
    val createdAt = timestamp("created_at").defaultExpression(CurrentTimestamp)
    val updatedAt = timestamp("updated_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

internal data class EmailTokenRow(val id: UUID, val accountId: UUID, val expiresAt: Instant, val usedAt: Instant?)

class EmailTokenRepository {
    internal fun insert(accountId: UUID, purpose: String, hash: ByteArray, expires: Instant) {
        EmailTokensTable.insert {
            it[id] = UUID.randomUUID(); it[EmailTokensTable.accountId] = accountId
            it[EmailTokensTable.purpose] = purpose; it[tokenHash] = hash; it[expiresAt] = expires
        }
    }
    internal fun find(hash: ByteArray, purpose: String, lock: Boolean): EmailTokenRow? {
        val query = EmailTokensTable.selectAll().where { (EmailTokensTable.tokenHash eq hash) and (EmailTokensTable.purpose eq purpose) }
        return (if (lock) query.forUpdate() else query).singleOrNull()?.let {
            EmailTokenRow(it[EmailTokensTable.id], it[EmailTokensTable.accountId], it[EmailTokensTable.expiresAt], it[EmailTokensTable.usedAt])
        }
    }
    internal fun use(id: UUID, now: Instant) { EmailTokensTable.update({ EmailTokensTable.id eq id }) {
        it[usedAt] = now; it[updatedAt] = now
    } }
    internal fun useAll(accountId: UUID, purpose: String, now: Instant) {
        EmailTokensTable.update({ (EmailTokensTable.accountId eq accountId) and (EmailTokensTable.purpose eq purpose) and EmailTokensTable.usedAt.isNull() }) {
            it[usedAt] = now; it[updatedAt] = now
        }
    }
}
