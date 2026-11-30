package com.pasitos.backend.web

import com.pasitos.backend.auth.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.ratelimit.*
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.thymeleaf.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver

fun Application.configureAccountWeb(service: EmailLinkService) {
    install(Thymeleaf) { setTemplateResolver(ClassLoaderTemplateResolver().apply {
        prefix = "templates/web/"; suffix = ".html"; characterEncoding = "UTF-8"
    }) }
    routing {
        rateLimit(RateLimitName("auth")) {
            route("/web") {
                get("/verify-email") {
                    try {
                        withContext(Dispatchers.IO) { service.verify(call.request.queryParameters["token"].orEmpty()) }
                        call.page("Tu email quedó verificado. Volvé a la app para continuar")
                    } catch (_: InvalidEmailLink) { call.invalidLink(true) }
                }
                get("/reset-password") {
                    val token = call.request.queryParameters["token"].orEmpty()
                    try {
                        withContext(Dispatchers.IO) { service.checkReset(token) }
                        call.page("Definí tu contraseña nueva", token = token)
                    } catch (_: InvalidEmailLink) { call.invalidLink(false) }
                }
                post("/reset-password") {
                    val fields = call.receiveParameters()
                    val token = fields["token"].orEmpty()
                    try {
                        withContext(Dispatchers.IO) { service.checkReset(token); service.reset(token, fields["password"].orEmpty()) }
                        call.page("Tu contraseña quedó actualizada y se cerraron todas las sesiones. Volvé a la app e iniciá sesión")
                    } catch (_: InvalidEmailLink) { call.invalidLink(false) }
                    catch (failure: AuthFailure) {
                        call.page(failure.fields?.get("password") ?: "Revisá la contraseña", HttpStatusCode.BadRequest, token)
                    }
                }
                for ((path, verification) in listOf("email-verification" to true, "password-reset" to false)) {
                    post("/$path") {
                        val email = call.receiveParameters()["email"].orEmpty()
                        val response = withContext(Dispatchers.IO) { service.request(email, verification) }
                        call.page(response.message)
                    }
                }
            }
        }
    }
}

private suspend fun ApplicationCall.invalidLink(verification: Boolean) = page(
    "El enlace no es válido, venció o ya fue usado. Podés pedir uno nuevo", HttpStatusCode.BadRequest,
    requestPath = if (verification) "/web/email-verification" else "/web/password-reset",
)

private suspend fun ApplicationCall.page(message: String, status: HttpStatusCode = HttpStatusCode.OK,
    token: String = "", requestPath: String = "") {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    response.headers.append("Referrer-Policy", "no-referrer")
    response.headers.append("X-Content-Type-Options", "nosniff")
    response.headers.append("Content-Security-Policy", "default-src 'none'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")
    response.status(status)
    respond(ThymeleafContent("account", mapOf("message" to message, "token" to token, "requestPath" to requestPath)))
}
