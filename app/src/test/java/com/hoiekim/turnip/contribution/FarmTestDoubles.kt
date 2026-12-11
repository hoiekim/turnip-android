package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.HttpRequest
import com.hoiekim.turnip.foundation.HttpResponse
import com.hoiekim.turnip.foundation.HttpTransport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.net.ConnectException
import java.net.URI
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Records every request and answers from a script, in order. With the script run out it fails as an unreachable
 * host does.
 */
class ScriptedFarm(replies: List<Reply>) {
    data class Reply(
        val status: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    )

    private val lock = ReentrantLock()
    private val replies = replies.toMutableList()
    private val recorded = mutableListOf<HttpRequest>()

    val requests: List<HttpRequest>
        get() = lock.withLock { recorded.toList() }

    /** Each request as "METHOD /path". */
    val calls: List<String>
        get() = requests.map { "${it.method} ${it.url.path}" }

    fun script(replies: List<Reply>) {
        lock.withLock { this.replies += replies }
    }

    val client: FarmClient
        get() = client(storefrontCountry = null)

    /** A client in [storefrontCountry]'s country, or with none to read for null. */
    fun client(storefrontCountry: String?): FarmClient = FarmClient(
        baseURL = URI("https://farm.test"),
        transport = HttpTransport { request -> answer(request) },
        storefrontCountry = { storefrontCountry },
    )

    private fun answer(request: HttpRequest): HttpResponse = lock.withLock {
        recorded += request
        if (replies.isEmpty()) throw ConnectException("Could not connect to the server.")
        val reply = replies.removeAt(0)
        HttpResponse(statusCode = reply.status, headers = reply.headers, body = reply.body.encodeToByteArray())
    }
}

/** Agreed here and recorded on the farm, so an upload goes straight to its source. */
fun FarmCredentials.agreeAndRecordOnFarm() {
    recordConsent()
    farmRecordedConsent()
}

/** Every Keystore operation, in memory. */
class MemorySecrets : SecretStore {
    private val lock = ReentrantLock()
    private val values = mutableMapOf<String, String>()

    override fun value(name: String): String? = lock.withLock { values[name] }

    override fun setValue(value: String, name: String) {
        lock.withLock { values[name] = value }
    }

    override fun removeValue(name: String) {
        lock.withLock { values.remove(name) }
    }

    override fun names(prefix: String): List<String> = lock.withLock { values.keys.filter { it.startsWith(prefix) } }
}

/** A request's JSON body, as the iOS tests read it with `JSONSerialization`. */
fun HttpRequest.jsonBody(): JsonObject = Json.parseToJsonElement(checkNotNull(body).decodeToString()).jsonObject

/** A request header by name, case-insensitively, as `URLRequest.value(forHTTPHeaderField:)`. */
fun HttpRequest.header(name: String): String? =
    headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
