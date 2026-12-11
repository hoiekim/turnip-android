package com.hoiekim.turnip.modelupdates

import com.hoiekim.turnip.foundation.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.net.URI

/**
 * The network boundary for OTA model updates, behind an interface so the whole flow is unit-testable against a mock —
 * no test may depend on a farm deployment being reachable.
 */
interface ModelUpdateClient {
    /**
     * Fetches the manifest at [endpoint] and returns its JSON as served, or `null` when the farm has promoted no model
     * yet. The service decodes it.
     */
    suspend fun fetchManifest(endpoint: URI): ByteArray?

    /** Downloads the model bytes, returning a file holding them. The caller owns the returned file. */
    suspend fun downloadModel(url: URI): File
}

/**
 * The production client over the app's [HttpTransport], `https`-only: the iOS app's `URLSessionModelUpdateClient`.
 * A download lands in a fresh file in [temporaryDirectory], as `URLSession.download` lands it in tmp.
 */
class HttpModelUpdateClient(
    private val transport: HttpTransport = HttpTransport.default,
    private val temporaryDirectory: () -> File = { AppDirectories.temporary },
) : ModelUpdateClient {
    override suspend fun fetchManifest(endpoint: URI): ByteArray? {
        requireHTTPS(endpoint)
        val response = send(endpoint)
        return manifestBody(response.body, response)
    }

    override suspend fun downloadModel(url: URI): File {
        requireHTTPS(url)
        val response = send(url)
        // The body of a failed download is an error document, not a model: it never reaches a file.
        requireSuccess(response)
        return withContext(Dispatchers.IO) {
            File.createTempFile("model-", ".download", temporaryDirectory()).apply { writeBytes(response.body) }
        }
    }

    private suspend fun send(url: URI): HttpResponse = try {
        transport.send(HttpRequest(method = "GET", url = url))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ModelUpdateError.Network(underlying = e.toString())
    }

    /**
     * Model bytes are trust material: refuse to fetch or download over plain `http` before any bytes move, rather than
     * relying on the platform's cleartext policy alone.
     */
    private fun requireHTTPS(url: URI) {
        if (url.scheme?.lowercase() != "https") throw ModelUpdateError.EndpointNotHTTPS
    }

    companion object {
        /**
         * The manifest's JSON from a response to `GET /api/models/current`: the body of a success, `null` for the
         * farm's `404 NO_MODEL` (nothing promoted yet, so nothing to do), and a failure for any other status, a 404
         * from some other route included.
         */
        fun manifestBody(data: ByteArray, response: HttpResponse): ByteArray? {
            if (response.statusCode == 404 && farmErrorCode(data) == "NO_MODEL") return null
            requireSuccess(response)
            return data
        }

        private fun requireSuccess(response: HttpResponse) {
            val status = response.statusCode
            if (status !in 200..<300) throw ModelUpdateError.Network(underlying = "HTTP $status")
        }

        private fun farmErrorCode(data: ByteArray): String? = try {
            TurnipJson.decodeFromString(FarmErrorBody.serializer(), data.decodeToString()).error.code
        } catch (_: Exception) {
            null
        }
    }
}

/** The farm's error body, `{"error": {"code": "NO_MODEL", ...}}`. */
@Serializable
private class FarmErrorBody(val error: Detail) {
    @Serializable
    class Detail(val code: String)
}
