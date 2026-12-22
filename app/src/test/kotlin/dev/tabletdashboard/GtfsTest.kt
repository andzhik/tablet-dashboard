package dev.tabletdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.InputStream

class GtfsTest {
    private val header = "trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type"

    private fun scan(text: String, vararg stops: String, input: InputStream = text.byteInputStream()): List<String> {
        val found = ArrayList<String>()
        Gtfs.scanStopTimes(input, stops.toSet()) { found += "${it["trip_id"]}@${it["stop_id"]}" }
        return found
    }

    @Test
    fun `finds only rows for the wanted stops`() {
        val text = "$header\n1,06:00:00,06:00:00,57455,1,0\n2,06:00:00,06:00:00,574551,1,0\n" +
            "3,06:00:00,06:00:00,5745,1,0\n57455,06:00:00,06:00:00,1,57455,0\n4,06:00:00,06:00:00,51095,1,0"
        assertEquals(listOf("1@57455", "4@51095"), scan(text, "57455", "51095"))
    }

    @Test
    fun `handles windows line endings, quotes and a byte order mark`() {
        val text = "\uFEFFtrip_id,stop_id\r\n1,57455\r\n\"2,x\",57455\r\n3,\"57455\"\r\n\"4\",9\r\n"
        assertEquals(listOf("1@57455", "2,x@57455", "3@57455"), scan(text, "57455"))
    }

    @Test
    fun `survives rows split across reads and rows longer than the buffer`() {
        val rows = (1..30_000).joinToString("\n") { "$it,06:00:00,06:00:00,${if (it % 1000 == 0) "57455" else "1"},1,0" }
        val long = "x".repeat(400_000) + ",06:00:00,06:00:00,57455,1,0"
        val slow = object : InputStream() {
            val source = "$header\n$rows\n$long\n".byteInputStream()
            override fun read() = source.read()
            override fun read(b: ByteArray, off: Int, len: Int) = source.read(b, off, minOf(len, 977))
        }
        assertEquals(31, scan("", "57455", input = slow).size)
    }

    @Test
    fun `reads times past midnight and rejects bad ones`() {
        assertEquals(25 * 3600 + 600, Gtfs.seconds("25:10:00"))
        assertEquals(6 * 3600, Gtfs.seconds(" 6:00:00"))
        assertNull(Gtfs.seconds(""))
        assertNull(Gtfs.seconds("06:00"))
    }

    @Test
    fun `splits quoted fields`() {
        assertEquals(listOf("STM", "Société, \"STM\"", ""), Gtfs.split("STM,\"Société, \"\"STM\"\"\","))
    }

    @Test
    fun `search ignores accents and case`() {
        assertEquals("cote-vertu / decarie", searchable("Côte-Vertu / Décarie"))
    }
}
