package dev.tabletdashboard

import java.io.InputStream

/** Readers for GTFS text files. They stream, because stop_times.txt alone is over 360 MB. */
object Gtfs {
    class Row(private val columns: Map<String, Int>, private val values: List<String>) {
        operator fun get(column: String): String = columns[column]?.let { values.getOrNull(it) }.orEmpty()
    }

    fun forEachRow(input: InputStream, action: (Row) -> Unit) {
        val lines = input.bufferedReader().lineSequence().iterator()
        if (!lines.hasNext()) return
        val columns = columnsOf(lines.next())
        for (line in lines) if (line.isNotBlank()) action(Row(columns, split(line)))
    }

    /**
     * Calls [action] for the rows of stop_times.txt that serve one of [stopIds].
     * It compares raw bytes, so the millions of other rows never become strings.
     */
    fun scanStopTimes(input: InputStream, stopIds: Set<String>, action: (Row) -> Unit) {
        val targets = stopIds.map { it.toByteArray() }
        val reader = LineReader(input)
        if (!reader.next()) return
        val columns = columnsOf(reader.text())
        val stopColumn = requireNotNull(columns["stop_id"]) { "stop_times.txt has no stop_id column" }

        while (reader.next()) {
            if (matches(reader, stopColumn, targets)) {
                val row = Row(columns, split(reader.text()))
                if (row["stop_id"] in stopIds) action(row)
            }
        }
    }

    /** Seconds from a time such as 25:10:00, or null when the field is empty or malformed. */
    fun seconds(time: String): Int? {
        val parts = time.trim().split(':').map { it.toIntOrNull() ?: return null }
        return if (parts.size == 3) parts[0] * 3600 + parts[1] * 60 + parts[2] else null
    }

    fun split(line: String): List<String> {
        if ('"' !in line) return line.trimEnd('\r').split(',')
        val out = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && line.getOrNull(i + 1) == '"' -> { field.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += field.toString(); field.setLength(0) }
                c == '\r' && !quoted -> Unit
                else -> field.append(c)
            }
            i++
        }
        out += field.toString()
        return out
    }

    private fun columnsOf(header: String) =
        split(header.removePrefix("\uFEFF")).withIndex().associate { (i, name) -> name.trim() to i }

    /** True when the row may match. A quoted row always counts, and the caller checks it properly. */
    private fun matches(line: LineReader, column: Int, targets: List<ByteArray>): Boolean {
        val bytes = line.buffer
        var i = line.start
        var skip = column
        while (skip > 0) {
            if (i >= line.end) return false
            val b = bytes[i++]
            if (b == QUOTE) return true
            if (b == COMMA) skip--
        }
        if (i < line.end && bytes[i] == QUOTE) return true
        for (target in targets) {
            val end = i + target.size
            if (end > line.end || (end < line.end && bytes[end] != COMMA && bytes[end] != CR)) continue
            var j = 0
            while (j < target.size && bytes[i + j] == target[j]) j++
            if (j == target.size) return true
        }
        return false
    }

    private const val QUOTE = '"'.code.toByte()
    private const val COMMA = ','.code.toByte()
    private const val CR = '\r'.code.toByte()
    private const val LF = '\n'.code.toByte()

    /** Exposes each line as a range of a reused buffer. */
    private class LineReader(private val input: InputStream) {
        var buffer = ByteArray(1 shl 17)
        var start = 0
        var end = 0
        private var position = 0
        private var limit = 0

        fun next(): Boolean {
            var scan = position
            while (true) {
                while (scan < limit) {
                    if (buffer[scan] == LF) {
                        start = position
                        end = scan
                        position = scan + 1
                        return true
                    }
                    scan++
                }
                val length = limit - position
                if (position > 0) {
                    System.arraycopy(buffer, position, buffer, 0, length)
                } else if (length == buffer.size) {
                    buffer = buffer.copyOf(buffer.size * 2)
                }
                position = 0
                limit = length
                scan = length
                val read = input.read(buffer, limit, buffer.size - limit)
                if (read < 0) {
                    if (length == 0) return false
                    start = 0
                    end = length
                    position = length
                    return true
                }
                limit += read
            }
        }

        fun text() = String(buffer, start, end - start, Charsets.UTF_8)
    }
}
