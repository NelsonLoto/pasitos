package com.pasitos.backend.auth.google

import com.pasitos.shared.api.auth.GoogleAuthRequest
import io.ktor.server.application.Application
import io.ktor.server.plugins.ratelimit.*
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun Application.configureGoogleAuth(service: GoogleAuthService) {
    routing {
        rateLimit(RateLimitName("auth")) {
            post("/api/v1/auth/google") {
                val request = call.receive<GoogleAuthRequest>()
                call.respond(withContext(Dispatchers.IO) { service.login(request) })
            }
        }
    }
}
