package dev.tabletdashboard

import com.google.protobuf.CodedOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class RealtimeParserTest {
    private fun message(write: CodedOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        CodedOutputStream.newInstance(bytes).apply(write).flush()
        return bytes.toByteArray()
    }

    private fun stop(sequence: Int, id: String, time: Long?, relationship: Int = 0) = message {
        writeUInt32(1, sequence)
        if (time != null) {
            writeByteArray(2, message { writeInt64(2, time - 5) })
            writeByteArray(3, message { writeInt32(1, 60); writeInt64(2, time) })
        }
        writeString(4, id)
        writeEnum(5, relationship)
    }

    private fun trip(id: String, relationship: Int, vararg stops: ByteArray) = message {
        writeString(1, "entity-$id")
        writeByteArray(3, message {
            writeByteArray(1, message {
                writeString(1, id)
                writeString(3, "20261222")
                writeEnum(4, relationship)
                writeString(5, "211")
                writeUInt32(6, 1)
            })
            stops.forEach { writeByteArray(2, it) }
            writeUInt64(4, 123) // a field the parser ignores
        })
    }

    @Test
    fun `reads trips and keeps only the wanted stops`() {
        val feed = message {
            writeByteArray(1, message { writeString(1, "2.0"); writeEnum(2, 0); writeUInt64(3, 1797967579) })
            writeByteArray(2, trip("1", 0, stop(17, "1", 100), stop(36, "57455", 200), stop(37, "2", 300)))
            writeByteArray(2, trip("2", 3))
            writeByteArray(2, trip("3", 0, stop(36, "57455", null, relationship = 1)))
            writeByteArray(2, message { writeString(1, "vehicle"); writeByteArray(4, byteArrayOf()) })
        }
        val result = RealtimeParser.parse(feed.inputStream(), setOf("57455"))

        assertEquals(1797967579000, result.epochMs)
        assertEquals(3, result.trips.size)
        val first = result.trip("1", 20261222)!!
        assertEquals(17, first.firstSequence)
        assertEquals(1, first.direction)
        assertEquals("211", first.routeId)
        assertEquals(listOf(200_000L), first.stops.map { it.epochMs })
        assertTrue(result.trip("2", 20261222)!!.cancelled)
        val skipped = result.trip("3", 20261222)!!.stops.single()
        assertTrue(skipped.skipped)
        assertNull(skipped.epochMs)
        assertNull(result.trip("1", 20261221))
    }
}
