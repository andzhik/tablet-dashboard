package dev.tabletdashboard

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class AdminServerTest {
    private class FakeBackend : AdminBackend {
        var hash = Pins.hash("123456")
        var key = ""
        override fun checkPin(pin: String) = Pins.verify(pin, hash)
        override fun setPin(pin: String) { hash = Pins.hash(pin) }
        override fun state() = JSONObject().put("hasKey", key.isNotEmpty())
        override fun searchStops(query: String) = JSONArray().put(query)
        override fun searchPlaces(query: String) = JSONArray()
        override fun setStops(stops: JSONArray) = throw IllegalArgumentException("Unknown stop")
        override fun setPlace(place: JSONObject) = error("boom")
        override fun setNight(night: JSONObject) = Unit
        override fun setStmKey(key: String) { this.key = key }
    }

    private var now = 1_000_000L
    private val backend = FakeBackend()
    private val server = AdminServer(0, backend, { "<html>page</html>" }) { now }

    @Before fun start() = server.start()
    @After fun stop() = server.stop()

    private class Reply(val code: Int, val body: String, val cookie: String?)

    private fun call(method: String, path: String, body: String? = null, cookie: String? = null, type: String = "application/json"): Reply {
        val connection = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        connection.requestMethod = method
        cookie?.let { connection.setRequestProperty("Cookie", it) }
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", type)
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val stream = if (connection.responseCode < 400) connection.inputStream else connection.errorStream
        return Reply(connection.responseCode, stream.bufferedReader().readText(), connection.getHeaderField("Set-Cookie")?.substringBefore(';'))
    }

    private fun login(pin: String = "123456") = call("POST", "/api/login", """{"pin":"$pin"}""")

    @Test
    fun `everything but the page needs a login`() {
        assertEquals(200, call("GET", "/").code)
        assertEquals(401, call("GET", "/api/state").code)
        assertEquals(401, call("PUT", "/api/key", """{"key":"k"}""").code)
        assertEquals(401, call("GET", "/api/state", cookie = "session=guess").code)
        assertEquals("", backend.key)
    }

    @Test
    fun `logged in requests work until logout or expiry`() {
        val cookie = login().cookie
        assertEquals("""{"hasKey":true}""", call("PUT", "/api/key", """{"key":" k "}""", cookie).body)
        assertEquals("k", backend.key)
        assertEquals("""{"results":["côte"]}""", call("GET", "/api/stops?q=c%C3%B4te", cookie = cookie).body)
        assertEquals(200, call("POST", "/api/logout", "{}", cookie).code)
        assertEquals(401, call("GET", "/api/state", cookie = cookie).code)

        val second = login().cookie
        now += 13 * 3_600_000L
        assertEquals(401, call("GET", "/api/state", cookie = second).code)
    }

    @Test
    fun `locks after five wrong PINs, then recovers`() {
        repeat(5) { assertEquals(403, login("000000").code) }
        assertEquals(429, login().code)
        now += 61_000
        assertEquals(200, login().code)
    }

    @Test
    fun `changing the PIN checks the old one and logs out other browsers`() {
        val mine = login().cookie
        val other = login().cookie
        assertEquals(400, call("PUT", "/api/pin", """{"current":"123456","new":"12"}""", mine).code)
        assertEquals(403, call("PUT", "/api/pin", """{"current":"999999","new":"654321"}""", mine).code)
        assertEquals(200, call("PUT", "/api/pin", """{"current":"123456","new":"654321"}""", mine).code)
        assertEquals(200, call("GET", "/api/state", cookie = mine).code)
        assertEquals(401, call("GET", "/api/state", cookie = other).code)
        assertEquals(403, login("123456").code)
        assertEquals(200, login("654321").code)
    }

    @Test
    fun `rejects bad requests with a message`() {
        val cookie = login().cookie
        assertEquals(415, call("PUT", "/api/key", "key=k", cookie, "text/plain").code)
        assertEquals(400, call("PUT", "/api/key", "{}", cookie).code)
        assertEquals("""{"error":"Unknown stop"}""", call("PUT", "/api/stops", """{"stops":[]}""", cookie).body)
        assertEquals(500, call("PUT", "/api/place", "{}", cookie).code)
        assertEquals(404, call("GET", "/api/nothing", cookie = cookie).code)
    }

    @Test
    fun `accepts home addresses and names only`() {
        listOf("192.168.1.20", "10.0.0.5", "172.16.0.9", "127.0.0.1", "fe80::1", "fd12::1").forEach {
            assertTrue(it, AdminServer.isHomeAddress(it))
        }
        listOf("8.8.8.8", "2607:f8b0::1", null).forEach { assertFalse("$it", AdminServer.isHomeAddress(it)) }
        listOf("192.168.1.20:8080", "localhost:8080", "tablet.local", "[fe80::1]:8080").forEach {
            assertTrue(it, AdminServer.isHomeHost(it))
        }
        listOf("evil.example.com:8080", null).forEach { assertFalse("$it", AdminServer.isHomeHost(it)) }
    }
}
