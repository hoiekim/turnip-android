package com.hoiekim.turnip.foundation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/**
 * One HTTP exchange, the shape `URLSession` gives the farm and model-update clients on iOS. Clients take an
 * [HttpTransport] so tests answer with canned responses, as the iOS tests do with a `URLProtocol` stub.
 */
data class HttpRequest(
    val method: String,
    val url: URI,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val timeoutSeconds: Double = 60.0,
) {
    override fun equals(other: Any?): Boolean = other is HttpRequest && method == other.method && url == other.url &&
        headers == other.headers && body.contentEqualsNullable(other.body)

    override fun hashCode(): Int = (method.hashCode() * 31 + url.hashCode()) * 31 + headers.hashCode()
}

data class HttpResponse(
    val statusCode: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
) {
    /** A header by name, case-insensitively, as `HTTPURLResponse.value(forHTTPHeaderField:)`. */
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    override fun equals(other: Any?): Boolean =
        other is HttpResponse && statusCode == other.statusCode && headers == other.headers && body.contentEquals(other.body)

    override fun hashCode(): Int = statusCode * 31 + body.contentHashCode()
}

fun interface HttpTransport {
    /** Sends [request]; throws [IOException] when no response arrived (offline, timed out, cancelled). */
    suspend fun send(request: HttpRequest): HttpResponse

    companion object {
        /** The device's own stack, `URLSession.shared`'s counterpart. */
        val default: HttpTransport = UrlConnectionTransport()
    }
}

/** [HttpTransport] over `HttpURLConnection`, on the IO dispatcher. */
class UrlConnectionTransport : HttpTransport {
    override suspend fun send(request: HttpRequest): HttpResponse = withContext(Dispatchers.IO) {
        val connection = request.url.toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = request.method
            val timeout = (request.timeoutSeconds * 1000).toInt()
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.instanceFollowRedirects = true
            request.headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            val body = request.body
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val headers = connection.headerFields
                .filterKeys { it != null }
                .mapValues { (_, v) -> v.joinToString(",") }
            HttpResponse(status, headers, bytes)
        } finally {
            connection.disconnect()
        }
    }
}

private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean =
    if (this == null || other == null) this === other else contentEquals(other)
