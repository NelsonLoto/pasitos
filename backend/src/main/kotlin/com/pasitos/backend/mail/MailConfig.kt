package com.pasitos.backend.mail

import java.net.URI

data class MailConfig(
    val host: String, val port: Int, val username: String?, val password: String?,
    val from: String, val publicBaseUrl: String, val startTls: Boolean,
) {
    init {
        require(host.isNotBlank() && port in 1..65535) { "SMTP_HOST o SMTP_PORT inválido" }
        require(from.matches(Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))) { "MAIL_FROM inválido" }
        val uri = URI(publicBaseUrl)
        require(uri.scheme in setOf("http", "https") && uri.host != null && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.path.orEmpty().trim('/').isEmpty()) { "PUBLIC_BASE_URL inválida" }
        require((username == null) == (password == null)) { "SMTP_USER y SMTP_PASSWORD deben configurarse juntos" }
    }
    override fun toString() = "MailConfig([redacted])"

    companion object {
        fun from(values: Map<String, String>, staging: Boolean): MailConfig {
            fun value(key: String, local: String): String = values[key]?.takeIf(String::isNotBlank)
                ?: if (staging) error("Falta la variable $key") else local
            val baseUrl = value("PUBLIC_BASE_URL", "http://localhost:8080").trimEnd('/')
            require(!staging || URI(baseUrl).scheme == "https") { "PUBLIC_BASE_URL debe usar HTTPS en staging" }
            return MailConfig(value("SMTP_HOST", "localhost"),
                value("SMTP_PORT", if (staging) "587" else "1025").toIntOrNull() ?: error("SMTP_PORT inválido"),
                values["SMTP_USER"]?.takeIf(String::isNotBlank), values["SMTP_PASSWORD"]?.takeIf(String::isNotBlank),
                value("MAIL_FROM", "Pasitos@localhost.test"), baseUrl, staging)
        }
    }
}
