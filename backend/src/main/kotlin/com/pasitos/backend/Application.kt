package com.pasitos.backend

import com.pasitos.backend.common.AppConfig
import com.pasitos.backend.common.DatabaseFactory
import com.pasitos.backend.common.configureErrors
import com.pasitos.backend.common.configureRequestLogging
import com.pasitos.backend.health.healthRoutes
import com.pasitos.backend.auth.AuthService
import com.pasitos.backend.auth.AuthTokens
import com.pasitos.backend.auth.PasswordHasher
import com.pasitos.backend.auth.configureAuth
import com.pasitos.backend.child.ChildService
import com.pasitos.backend.child.configureChildren
import com.pasitos.backend.sync.SyncService
import com.pasitos.backend.sync.configureSync
import java.time.Clock
import com.pasitos.backend.auth.EmailLinkService
import com.pasitos.backend.mail.SmtpAccountMail
import com.pasitos.backend.web.configureAccountWeb
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing

fun main() {
    val config = AppConfig.fromEnvironment()
    embeddedServer(Netty, host = config.host, port = config.port) { module(config) }.start(wait = true)
}

fun Application.module(config: AppConfig = AppConfig.fromEnvironment()) {
    val database = DatabaseFactory(config.database)
    monitor.subscribe(ApplicationStopped) { database.close() }
    configureHttp(database::isHealthy)
    val clock = Clock.systemUTC()
    val passwords = PasswordHasher()
    val mail = SmtpAccountMail(config.mail)
    monitor.subscribe(ApplicationStopped) { mail.close() }
    val emailLinks = EmailLinkService(database.database, mail, config.mail.publicBaseUrl, clock, passwords)
    configureAuth(AuthService(database.database, config.auth, AuthTokens(config.auth, clock), passwords, clock, emailLinks), config.auth, emailLinks)
    configureAccountWeb(emailLinks)
    configureChildren(ChildService(database.database, clock, productionChildPurgers()))
    configureSync(SyncService(database.database, productionSyncRegistry(clock)))
}

internal fun Application.configureHttp(isDatabaseHealthy: () -> Boolean) {
    install(ContentNegotiation) { json() }
    configureRequestLogging()
    configureErrors()
    routing { healthRoutes(isDatabaseHealthy) }
}
