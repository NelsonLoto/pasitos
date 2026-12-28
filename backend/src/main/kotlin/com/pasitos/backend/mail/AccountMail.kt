package com.pasitos.backend.mail

import org.simplejavamail.api.mailer.config.TransportStrategy
import org.simplejavamail.email.EmailBuilder
import org.simplejavamail.recipient.RecipientBuilder
import jakarta.mail.Message.RecipientType
import org.simplejavamail.mailer.MailerBuilder
import org.thymeleaf.TemplateEngine
import org.thymeleaf.context.Context
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.util.Locale

/** Inyectable para pruebas; el arranque real siempre usa SMTP. Nunca registrar destinatarios o links. */
fun interface AccountMail {
    fun send(email: String, link: String, verification: Boolean)
}

class SmtpAccountMail(private val config: MailConfig) : AccountMail, AutoCloseable {
    private val mailer = MailerBuilder.withSMTPServer(config.host, config.port, config.username, config.password)
        .withTransportStrategy(if (config.startTls) TransportStrategy.SMTP_TLS else TransportStrategy.SMTP)
        .withSessionTimeout(10_000).buildMailer()
    private fun engine(mode: TemplateMode, suffix: String) = TemplateEngine().apply {
        setTemplateResolver(ClassLoaderTemplateResolver().apply {
            prefix = "templates/mail/"; this.suffix = suffix; templateMode = mode; characterEncoding = "UTF-8"
        })
    }
    private val html = engine(TemplateMode.HTML, ".html")
    private val text = engine(TemplateMode.TEXT, ".txt")
    override fun send(email: String, link: String, verification: Boolean) {
        val context = Context(Locale.forLanguageTag("es-AR"), mapOf(
            "link" to link,
            "title" to if (verification) "Verificá tu email" else "Recuperá tu contraseña",
            "instructions" to if (verification) "El enlace vence en 24 horas y se puede usar una sola vez."
                else "El enlace vence en 60 minutos y se puede usar una sola vez. Si no lo pediste, ignorá este mensaje.",
        ))
        mailer.sendMail(EmailBuilder.startingBlank().from("Pasitos", config.from)
            .withRecipients(RecipientBuilder().withAddress(email).withType(RecipientType.TO).build())
            .withSubject(if (verification) "Pasitos: verificá tu email" else "Pasitos: recuperá tu contraseña")
            .withPlainText(text.process("account-link", context)).withHTMLText(html.process("account-link", context))
            .buildEmail(), false)
    }
    override fun close() { mailer.close() }
}
