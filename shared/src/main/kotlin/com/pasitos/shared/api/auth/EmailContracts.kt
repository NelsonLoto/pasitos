package com.pasitos.shared.api.auth

import kotlinx.serialization.Serializable

@Serializable
data class EmailRequest(val email: String) {
    override fun toString() = "EmailRequest([redacted])"
}

@Serializable
data class EmailRequestResponse(val message: String)
