package com.pasitos.backend.auth.google

import com.auth0.jwk.JwksHttpClient
import com.auth0.jwk.JwksHttpResponse
import java.io.IOException
import java.net.URL
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

internal class GoogleKeyRateExceeded : IOException("google_key_fetch_rate_exceeded")

/** jwks-rsa puede repetir el GET ante un kid ausente: limitar las descargas, no solo get(kid). */
internal class LimitedGoogleJwksHttpClient(
    private val delegate: JwksHttpClient, private val nanoTime: () -> Long = System::nanoTime,
) : JwksHttpClient {
    private val requests = ArrayDeque<Long>()
    override fun fetch(url: URL): JwksHttpResponse {
        synchronized(requests) {
            val now = nanoTime()
            while (requests.isNotEmpty() && now - requests.first >= TimeUnit.MINUTES.toNanos(1)) requests.removeFirst()
            if (requests.size >= 10) throw GoogleKeyRateExceeded()
            requests.addLast(now)
        }
        return delegate.fetch(url)
    }
}

/** TLS estándar del JDK, tiempos acotados y sin seguir redirecciones. */
internal class GoogleJwksTransport : JwksHttpClient {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER).build()
    override fun fetch(url: URL): JwksHttpResponse {
        val request = HttpRequest.newBuilder(url.toURI()).timeout(Duration.ofSeconds(3))
            .header("Accept", "application/json").GET().build()
        val response = try { http.send(request, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8)) }
        catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("google_key_fetch_interrupted")
        }
        if (response.statusCode() != 200) throw IOException("google_key_fetch_unavailable")
        return JwksHttpResponse(response.body(), response.headers().map())
    }
}
