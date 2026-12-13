package com.lucasdss.ftpmusic.app.data.network

import com.lucasdss.ftpmusic.app.BuildConfig
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.UUID
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Puts a short [HEADER] on each call to the music gateway and records the same
 * id when the call fails. ftpmusic-session logs that header on its failure
 * line, so one id matches a Share-diagnostics line to a server line.
 *
 * Success is silent. Ordinary Subsonic 4xx responses are silent. Party and
 * library 4xx, any 5xx, timeouts, and other I/O failures are kept. Cancelled
 * calls are not.
 */
class RequestTraceInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val reqId = newRequestId()
        val request = chain.request().newBuilder().header(HEADER, reqId).build()
        val path = request.url.encodedPath
        val method = request.method
        return try {
            val response = chain.proceed(request)
            if (shouldLogStatus(path, response.code)) {
                logOutcome(reqId, method, path, "status=${response.code}")
            }
            response
        } catch (e: IOException) {
            if (shouldLogIOException(e)) {
                logOutcome(reqId, method, path, "err=${e.javaClass.simpleName}", e)
            }
            throw e
        }
    }

    companion object {
        const val HEADER = "X-Request-Id"
        private const val TAG = "ftpmusic-http"

        internal fun shouldLogStatus(path: String, code: Int): Boolean {
            if (code >= 500) return true
            return code >= 400 && path.contains("/rest/ext/")
        }

        /**
         * OkHttp call timeouts are [InterruptedIOException] with message
         * "timeout", not [SocketTimeoutException]. Cancellation uses a different
         * message and stays out of the ring.
         */
        internal fun shouldLogIOException(e: IOException): Boolean = when (e) {
            is SocketTimeoutException -> true
            is InterruptedIOException -> e.message == "timeout"
            else -> true
        }

        internal fun traceLine(reqId: String, method: String, path: String, outcome: String): String =
            "req=$reqId ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) $method $path $outcome"

        internal fun logOutcome(
            reqId: String,
            method: String,
            path: String,
            outcome: String,
            error: Throwable? = null,
        ) {
            val line = traceLine(reqId, method, path, outcome)
            if (error == null) DiagnosticLog.w(TAG, line) else DiagnosticLog.w(TAG, line, error)
        }

        internal fun newRequestId(): String = UUID.randomUUID().toString().replace("-", "").take(16)
    }
}
