package dev.tabletdashboard

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException

class HttpException(val code: Int, message: String) : IOException(message)

object Http {
    /** Any clock before this app existed is wrong. */
    private const val EARLIEST_VALID_TIME = 1_796_000_000_000L // 2026-11-29
    private const val MAX_CLOCK_ERROR_MS = 2 * 60_000L

    @Volatile
    private var clockLooksWrong = false

    fun clockIsWrong() = clockLooksWrong || System.currentTimeMillis() < EARLIEST_VALID_TIME

    fun <T> get(url: String, headers: Map<String, String> = emptyMap(), read: (HttpURLConnection, InputStream) -> T): T =
        open(url, headers) { connection ->
            if (connection.responseCode != 200) throw failure(connection)
            checkClock(connection)
            connection.inputStream.use { read(connection, it) }
        }

    /** Like [get], but returns null when the server answers 304 Not Modified. */
    fun <T> getIfChanged(url: String, etag: String?, read: (HttpURLConnection, InputStream) -> T): T? =
        open(url, if (etag == null) emptyMap() else mapOf("If-None-Match" to etag)) { connection ->
            when (connection.responseCode) {
                200 -> connection.inputStream.use { read(connection, it) }
                304 -> null
                else -> throw failure(connection)
            }
        }

    private fun <T> open(url: String, headers: Map<String, String>, use: (HttpURLConnection) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        for ((name, value) in headers) connection.setRequestProperty(name, value)
        try {
            return use(connection)
        } catch (e: IOException) {
            if (generateSequence<Throwable>(e) { it.cause }.take(10)
                    .any { it is CertificateNotYetValidException || it is CertificateExpiredException }
            ) {
                clockLooksWrong = true
            }
            throw e
        } finally {
            connection.disconnect()
        }
    }

    private fun checkClock(connection: HttpURLConnection) {
        val serverTime = connection.date
        if (serverTime > 0) clockLooksWrong = Math.abs(serverTime - System.currentTimeMillis()) > MAX_CLOCK_ERROR_MS
    }

    private fun failure(connection: HttpURLConnection): HttpException {
        val body = connection.errorStream?.use { stream ->
            val buffer = ByteArray(200)
            String(buffer, 0, stream.read(buffer).coerceAtLeast(0)).trim()
        }.orEmpty()
        return HttpException(connection.responseCode, "HTTP ${connection.responseCode} $body".trim())
    }
}
