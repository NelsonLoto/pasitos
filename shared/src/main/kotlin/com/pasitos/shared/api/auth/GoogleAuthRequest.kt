package com.pasitos.shared.api.auth

import kotlinx.serialization.Serializable

@Serializable
data class GoogleAuthRequest(
    val idToken: String,
    val acceptTerms: Boolean = false,
    val firstName: String? = null,
    val lastName: String? = null,
    val deviceLabel: String? = null,
) {
    override fun toString() = "GoogleAuthRequest([redacted])"
}
