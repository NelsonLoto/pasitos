package com.pasitos.backend.child

import com.pasitos.backend.auth.caller
import com.pasitos.backend.common.childNotFound
import com.pasitos.backend.common.invalidInput
import com.pasitos.backend.sync.syncUuid
import com.pasitos.shared.api.child.ChildDeletionExpectation
import com.pasitos.shared.api.child.CreateChildRequest
import com.pasitos.shared.api.child.UpdateChildRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.ratelimit.*
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** /api/v1/children (12 · API, Hijos). Va después de configureAuth, que instala el límite "account". */
fun Application.configureChildren(service: ChildService) {
    routing {
        route("/api/v1/children") {
            authenticate("session") {
                rateLimit(RateLimitName("account")) {
                    post {
                        val request = call.receive<CreateChildRequest>()
                        val caller = call.caller()
                        val result = withContext(Dispatchers.IO) { service.create(caller, request) }
                        call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.OK, result.child)
                    }
                    route("/{id}") {
                        get {
                            val caller = call.caller()
                            val childId = call.childId()
                            call.respond(withContext(Dispatchers.IO) { service.get(caller, childId) })
                        }
                        patch {
                            val caller = call.caller()
                            val childId = call.childId()
                            val request = call.receive<UpdateChildRequest>()
                            call.respond(withContext(Dispatchers.IO) { service.update(caller, childId, request) })
                        }
                        get("/deletion-preview") {
                            val caller = call.caller()
                            val childId = call.childId()
                            call.respond(withContext(Dispatchers.IO) { service.deletionPreview(caller, childId) })
                        }
                        delete {
                            val caller = call.caller()
                            val childId = call.childId()
                            val expected = ChildDeletionExpectation.fromWireName(call.request.queryParameters[ChildDeletionExpectation.QUERY_PARAMETER])
                                ?: throw invalidInput(mapOf(ChildDeletionExpectation.QUERY_PARAMETER to "Indicá si se elimina el perfil o si dejás de ser tutor"))
                            withContext(Dispatchers.IO) { service.delete(caller, childId, expected) }
                            call.respond(HttpStatusCode.NoContent)
                        }
                    }
                }
            }
        }
    }
}

/** Un id que no es un UUID no puede existir: responde 404, como un niño ajeno. */
private fun ApplicationCall.childId(): UUID = syncUuid(parameters["id"].orEmpty()) ?: throw childNotFound()
