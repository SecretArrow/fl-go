package com.secretarrow.flgo.core.net

import com.secretarrow.flgo.core.chain.FlConstants
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Shared blocking HTTP plumbing for every outbound request (port of core/src/http.rs).
 *
 * Policy (contract, 2026-12-07):
 * - one shared [OkHttpClient] (HTTP/2, gzip automatic via transparency);
 * - **User-Agent**: the Chrome-Android reduced UA for all requests;
 * - timeouts: 10 s connect, 60 s total (call timeout);
 * - exactly one retry when the transport itself fails (DNS / connect / TLS /
 *   read timeout). HTTP error statuses are *not* retried — callers inspect
 *   them (e.g. the captcha-gated faucet claim).
 */
class FlHttp(
    connectTimeoutSeconds: Long = 10,
    totalTimeoutSeconds: Long = 60,
    userAgent: String = FlConstants.UA_CHROME_ANDROID,
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .callTimeout(totalTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(totalTimeoutSeconds, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(
                    chain
                        .request()
                        .newBuilder()
                        .header("User-Agent", userAgent)
                        .build(),
                )
            }.build()

    /** Sends a GET, returning the raw body text. Fails on non-2xx responses. */
    fun getText(url: String): String =
        execute(Request.Builder().url(url).get()) { response ->
            require(response.isSuccessful) { "GET $url returned HTTP ${response.code}" }
            response.body?.string().orEmpty()
        }

    /** Sends a POST with a JSON body, returning the raw body text. HTTP statuses are not thrown. */
    fun postJson(
        url: String,
        jsonBody: String,
        bearerToken: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpResponse {
        val builder =
            Request
                .Builder()
                .url(url)
                .post(jsonBody.toRequestBody(jsonMediaType))
        bearerToken?.let { builder.header("Authorization", "Bearer $it") }
        extraHeaders.forEach { (name, value) -> builder.header(name, value) }
        return execute(builder) { response ->
            val headers =
                buildMap {
                    response.headers.names().forEach { name ->
                        val values = response.headers(name)
                        if (!values.isNullOrEmpty()) put(name.lowercase(), values.joinToString(", "))
                    }
                }
            HttpResponse(
                code = response.code,
                body = response.body?.string().orEmpty(),
                headers = headers,
            )
        }
    }

    /** Sends a GET with an optional bearer token; throws on non-2xx. */
    fun getJson(
        url: String,
        bearerToken: String? = null,
    ): String {
        val builder = Request.Builder().url(url).get()
        bearerToken?.let { builder.header("Authorization", "Bearer $it") }
        return execute(builder) { response ->
            require(response.isSuccessful) { "GET $url returned HTTP ${response.code}" }
            response.body?.string().orEmpty()
        }
    }

    /**
     * Executes the request, retrying exactly once when the transport itself
     * fails. HTTP error statuses are returned to the caller as-is.
     */
    private fun <T> execute(
        builder: Request.Builder,
        handler: (Response) -> T,
    ): T {
        var lastError: String = ""
        for (attempt in 1..2) {
            try {
                client.newCall(builder.build()).execute().use { response -> return handler(response) }
            } catch (e: IOException) {
                lastError = "network error (attempt $attempt/2): ${e.message ?: e.javaClass.simpleName}"
            }
        }
        throw IOException(lastError)
    }
}

/**
 * Minimal response view for callers that must inspect the HTTP status (and
 * selected headers, e.g. `Retry-After` on faucet refusals). Header names are
 * lowercased for case-insensitive lookup via [header].
 */
data class HttpResponse(
    val code: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    val isSuccessful: Boolean
        get() = code in 200..299

    /** Case-insensitive header lookup, e.g. `response.header("Retry-After")`. */
    fun header(name: String): String? = headers[name.lowercase()]
}
