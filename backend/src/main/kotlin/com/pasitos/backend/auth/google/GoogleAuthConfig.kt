package com.pasitos.backend.auth.google

/** Cliente web público del proyecto pasitos-751c4, documentado en 30 · Infraestructura. */
data class GoogleAuthConfig(val clientId: String = DEFAULT_CLIENT_ID) {
    init { require(clientId.isNotBlank() && clientId.matches(Regex("[A-Za-z0-9_.-]+"))) { "GOOGLE_CLIENT_ID inválido" } }
    companion object {
        const val DEFAULT_CLIENT_ID = "627692337820-lao7eidv67os92k7mpqhrgoudh2belf9.apps.googleusercontent.com"
    }
}
