package dev.tabletdashboard

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.security.SecureRandom
import java.util.logging.Level
import java.util.logging.Logger

/** What the admin panel can read and change. Setters throw [IllegalArgumentException] on bad input. */
interface AdminBackend {
    fun checkPin(pin: String): Boolean
    fun setPin(pin: String)
    fun state(): JSONObject
    fun searchStops(query: String): JSONArray
    fun searchPlaces(query: String): JSONArray
    fun setStops(stops: JSONArray)
    fun setPlace(place: JSONObject)
    fun setNight(night: JSONObject)
    fun setStmKey(key: String)
}

class AdminServer(
    port: Int,
    private val backend: AdminBackend,
    private val page: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) : NanoHTTPD(port) {
    private val sessions = LinkedHashMap<String, Long>()
    private var failures = 0
    private var lockedUntil = 0L

    override fun serve(session: IHTTPSession): Response {
        val response = try {
            route(session)
        } catch (e: Rejected) {
            error(e.status, e.message.orEmpty())
        } catch (e: IllegalArgumentException) {
            error(Status.BAD_REQUEST, e.message ?: "Invalid request")
        } catch (e: JSONException) {
            error(Status.BAD_REQUEST, "Invalid request")
        } catch (e: IOException) {
            error(Status.INTERNAL_ERROR, "The tablet could not reach the internet")
        } catch (e: Exception) {
            Logger.getLogger("AdminServer").log(Level.WARNING, "Request failed: ${session.uri}", e)
            error(Status.INTERNAL_ERROR, "Something went wrong on the tablet")
        }
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("X-Content-Type-Options", "nosniff")
        response.addHeader("X-Frame-Options", "DENY")
        response.addHeader("Content-Security-Policy", "default-src 'self' 'unsafe-inline'; frame-ancestors 'none'")
        return response
    }

    private fun route(session: IHTTPSession): Response {
        if (!isHomeAddress(session.remoteIpAddress) || !isHomeHost(session.headers["host"])) {
            throw Rejected(Status.FORBIDDEN, "Only available on the home network")
        }
        val uri = session.uri
        if (session.method == Method.GET && uri == "/") {
            return newFixedLengthResponse(Status.OK, "text/html; charset=utf-8", page())
        }
        val body = if (session.method == Method.GET) JSONObject() else readBody(session)
        if (session.method == Method.POST && uri == "/api/login") return login(body)

        val token = session.cookies.read(COOKIE)
        if (!isActive(token)) throw Rejected(Status.UNAUTHORIZED, "Enter the PIN")
        val query = session.parameters["q"]?.firstOrNull().orEmpty().trim()
        when ("${session.method} $uri") {
            "GET /api/state" -> return json(backend.state())
            "GET /api/stops" -> return json(JSONObject().put("results", backend.searchStops(query)))
            "GET /api/places" -> return json(JSONObject().put("results", backend.searchPlaces(query)))
            "PUT /api/stops" -> backend.setStops(body.getJSONArray("stops"))
            "PUT /api/place" -> backend.setPlace(body)
            "PUT /api/night" -> backend.setNight(body)
            "PUT /api/key" -> backend.setStmKey(body.getString("key").trim())
            "PUT /api/pin" -> changePin(body, token)
            "POST /api/logout" -> synchronized(this) { sessions.remove(token) }
            else -> throw Rejected(Status.NOT_FOUND, "Not found")
        }
        return json(backend.state())
    }

    private fun login(body: JSONObject): Response {
        verifyPin(body.getString("pin"))
        val token = Pins.hex(ByteArray(24).also { SecureRandom().nextBytes(it) })
        synchronized(this) {
            sessions[token] = clock() + SESSION_MS
            while (sessions.size > MAX_SESSIONS) sessions.remove(sessions.keys.first())
        }
        return json(JSONObject().put("ok", true)).apply {
            addHeader("Set-Cookie", "$COOKIE=$token; Path=/; HttpOnly; SameSite=Strict; Max-Age=${SESSION_MS / 1000}")
        }
    }

    private fun changePin(body: JSONObject, token: String?) {
        val pin = body.getString("new")
        require(Pins.isValid(pin)) { "The PIN must be 6 to 12 digits" }
        verifyPin(body.getString("current"))
        backend.setPin(pin)
        synchronized(this) { sessions.keys.retainAll { it == token } }
    }

    /** Holds the lock while checking, so parallel guesses can't get around the limit. */
    @Synchronized
    private fun verifyPin(pin: String) {
        if (clock() < lockedUntil) throw Rejected(Status.TOO_MANY_REQUESTS, "Too many attempts. Wait a minute and try again.")
        if (backend.checkPin(pin)) {
            failures = 0
            return
        }
        if (++failures >= MAX_FAILURES) {
            failures = 0
            lockedUntil = clock() + LOCK_MS
        }
        throw Rejected(Status.FORBIDDEN, "Wrong PIN")
    }

    @Synchronized
    fun clearSessions() = sessions.clear()

    @Synchronized
    private fun isActive(token: String?): Boolean {
        val expires = sessions[token ?: return false] ?: return false
        return clock() < expires
    }

    /** Browsers can't send JSON to another site without permission, so requiring it blocks forged requests. */
    private fun readBody(session: IHTTPSession): JSONObject {
        val length = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY) throw Rejected(Status.PAYLOAD_TOO_LARGE, "Request is too large").also { session.inputStream.close() }
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = session.inputStream.read(bytes, read, length - read)
            if (n < 0) throw Rejected(Status.BAD_REQUEST, "Incomplete request")
            read += n
        }
        if (session.headers["content-type"]?.startsWith("application/json") != true) {
            throw Rejected(Status.UNSUPPORTED_MEDIA_TYPE, "Send JSON")
        }
        return if (length == 0) JSONObject() else JSONObject(String(bytes, Charsets.UTF_8))
    }

    private fun json(body: JSONObject, status: Status = Status.OK) =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body.toString())

    private fun error(status: Status, message: String) = json(JSONObject().put("error", message), status)

    private class Rejected(val status: Status, message: String) : Exception(message)

    companion object {
        const val PORT = 8080
        private const val COOKIE = "session"
        private const val SESSION_MS = 12 * 3_600_000L
        private const val MAX_SESSIONS = 20
        private const val MAX_FAILURES = 5
        private const val LOCK_MS = 60_000L
        private const val MAX_BODY = 64 * 1024

        fun isHomeAddress(ip: String?): Boolean {
            val address = runCatching { InetAddress.getByName(ip ?: return false) }.getOrNull() ?: return false
            val isUniqueLocalV6 = address.address.size == 16 && (address.address[0].toInt() and 0xFE) == 0xFC
            return address.isSiteLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || isUniqueLocalV6
        }

        /** Refuses public host names, so a website can't reach the panel by pointing its own name at the tablet. */
        fun isHomeHost(header: String?): Boolean {
            val host = header?.lowercase() ?: return false
            if (host.startsWith("[")) return true
            val name = host.substringBefore(':')
            return name.matches(Regex("[0-9.]+")) || '.' !in name ||
                listOf(".local", ".lan", ".home", ".home.arpa").any(name::endsWith)
        }
    }
}
