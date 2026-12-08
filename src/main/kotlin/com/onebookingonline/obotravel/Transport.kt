package com.onebookingonline.obotravel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/** One HTTP answer, read whole (and under the cap). */
internal class HttpAnswer(
    val status: Int,
    val body: ByteArray,
    private val headers: Map<String, List<String>> = emptyMap(),
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

/** Raised inside a transport when an answer is over the size cap. */
internal class AnswerTooLarge(val status: Int) : IOException("the answer is over the size cap")

/**
 * Sends one POST and reads the answer. A transport never follows a redirect
 * and never sends twice. For a 3xx or a 401 it returns the status without
 * reading the body. The client wraps every call in its own timeout.
 */
internal fun interface Transport {
    suspend fun post(url: URI, headers: Map<String, String>, body: ByteArray): HttpAnswer
}

internal fun skipsBody(status: Int): Boolean = status in 300..399 || status == 401

/**
 * java.net.http is on every JVM from 11 on but not in the Android runtime;
 * there the client uses HttpURLConnection with the same rules.
 */
internal fun defaultTransport(timeout: Duration, maxBytes: Long): Transport =
    if (runCatching { Class.forName("java.net.http.HttpClient") }.isSuccess) {
        JdkHttpTransport(timeout, maxBytes)
    } else {
        UrlConnectionTransport(timeout, maxBytes)
    }

/** The transport on the JVM: java.net.http with redirects switched off. */
internal class JdkHttpTransport(private val timeout: Duration, private val maxBytes: Long) : Transport {
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(timeout.toJavaDuration())
        .build()

    override suspend fun post(url: URI, headers: Map<String, String>, body: ByteArray): HttpAnswer {
        val request = HttpRequest.newBuilder(url)
            .timeout(timeout.toJavaDuration())
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        val response = client.sendAsync(request) { info -> bodySubscriber(info) }.await()
        return HttpAnswer(response.statusCode(), response.body(), response.headers().map())
    }

    private fun bodySubscriber(info: HttpResponse.ResponseInfo): HttpResponse.BodySubscriber<ByteArray> {
        val status = info.statusCode()
        if (skipsBody(status)) return HttpResponse.BodySubscribers.replacing(ByteArray(0))
        val declared = info.headers().firstValueAsLong("Content-Length").orElse(-1L)
        return CappedSubscriber(maxBytes, status, declaredTooLarge = declared > maxBytes)
    }
}

/** Collects a body and fails as soon as it grows over the cap. */
private class CappedSubscriber(
    private val maxBytes: Long,
    private val status: Int,
    private val declaredTooLarge: Boolean,
) : HttpResponse.BodySubscriber<ByteArray> {
    private val result = CompletableFuture<ByteArray>()
    private val buffer = ByteArrayOutputStream()
    private var subscription: Flow.Subscription? = null
    private var received = 0L

    override fun getBody(): CompletionStage<ByteArray> = result

    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        if (declaredTooLarge) {
            subscription.cancel()
            result.completeExceptionally(AnswerTooLarge(status))
        } else {
            subscription.request(Long.MAX_VALUE)
        }
    }

    override fun onNext(item: List<ByteBuffer>) {
        if (result.isDone) return
        for (chunk in item) {
            received += chunk.remaining()
            if (received > maxBytes) {
                subscription?.cancel()
                result.completeExceptionally(AnswerTooLarge(status))
                return
            }
            val bytes = ByteArray(chunk.remaining())
            chunk.get(bytes)
            buffer.write(bytes)
        }
    }

    override fun onError(throwable: Throwable) {
        result.completeExceptionally(throwable)
    }

    override fun onComplete() {
        result.complete(buffer.toByteArray())
    }
}

/**
 * The transport where java.net.http is missing (Android). Fixed length
 * streaming mode, so the connection cannot send the request a second time.
 */
internal class UrlConnectionTransport(private val timeout: Duration, private val maxBytes: Long) : Transport {
    override suspend fun post(url: URI, headers: Map<String, String>, body: ByteArray): HttpAnswer =
        runInterruptible(Dispatchers.IO) { exchange(url, headers, body) }

    private fun exchange(url: URI, headers: Map<String, String>, body: ByteArray): HttpAnswer {
        val millis = timeout.inWholeMilliseconds.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        val connection = url.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = millis
            connection.readTimeout = millis
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            val status = try {
                connection.outputStream.use { it.write(body) }
                connection.responseCode
            } catch (e: HttpRetryException) {
                // Raised in streaming mode for a 401 or a redirect: the status is all we need.
                return HttpAnswer(e.responseCode(), ByteArray(0))
            }
            val responseHeaders = connection.headerFields.filterKeys { it != null }
            if (skipsBody(status)) return HttpAnswer(status, ByteArray(0), responseHeaders)
            if (connection.contentLengthLong > maxBytes) throw AnswerTooLarge(status)
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val data = stream?.use { readCapped(it, status) } ?: ByteArray(0)
            return HttpAnswer(status, data, responseHeaders)
        } finally {
            connection.disconnect()
        }
    }

    private fun readCapped(input: InputStream, status: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw AnswerTooLarge(status)
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }
}
