package dev.tabletdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

class TimetableSyncTest {
    @get:Rule val folder = TemporaryFolder()

    private class Memory : TimetableMemory {
        override var gtfsEtag: String? = null
        override var gtfsCheckedAt = 0L
        override var importedStops: Set<String>? = null
        override var importVersion = 1
    }

    private val memory = Memory()
    private val downloads = ArrayList<String?>()
    private val imports = ArrayList<Pair<String, Set<String>>>()
    private var status: String? = null
    private var now = 1_800_000_000_000L
    private var onDownload: () -> Pair<File, String?>? = { newFile("v1") to "v1" }
    private var onImport: () -> Unit = {}
    private lateinit var zip: File
    private lateinit var sync: TimetableSync

    @Before
    fun setUp() {
        zip = File(folder.root, "gtfs.zip")
        sync = TimetableSync(
            zip, memory,
            download = { downloads += it; onDownload() },
            import = { file, stops -> onImport(); imports += file.readText() to stops },
            status = { status = it },
        )
    }

    private fun newFile(text: String) = File(folder.root, "gtfs.zip.new").apply { writeText(text) }

    private fun refresh(vararg stops: String, afterMinutes: Int = 0): Throwable? {
        now += afterMinutes * 60_000L
        return runCatching { sync.refresh(now, stops.toSet()) }.exceptionOrNull()
    }

    @Test
    fun `downloads once, then checks daily with the ETag`() {
        assertNull(refresh("a"))
        assertNull(refresh("a", afterMinutes = 1))
        assertEquals(listOf(null), downloads)
        assertEquals("v1", zip.readText())

        onDownload = { null }
        assertNull(refresh("a", afterMinutes = 24 * 60))
        assertEquals(listOf(null, "v1"), downloads)
        assertEquals(listOf("v1" to setOf("a")), imports)

        onDownload = { newFile("v2") to "v2" }
        assertNull(refresh("a", afterMinutes = 24 * 60))
        assertEquals("v2" to setOf("a"), imports.last())
        assertNull(status)
    }

    @Test
    fun `a new stop is imported from the saved file`() {
        refresh("a")
        assertNull(refresh("a", "b", afterMinutes = 1))
        assertEquals("v1" to setOf("a", "b"), imports.last())
        assertEquals(1, downloads.size)
    }

    @Test
    fun `a new stop is imported even when STM is down`() {
        refresh("a")
        onDownload = { throw IOException("HTTP 503") }
        assertTrue(refresh("a", "b", afterMinutes = 25 * 60) is IOException)
        assertEquals("v1" to setOf("a", "b"), imports.last())
        assertEquals("Timetable update failed, using the previous one", status)

        refresh("a", "b", afterMinutes = 14)
        assertEquals(2, downloads.size)
        onDownload = { null }
        assertNull(refresh("a", "b", afterMinutes = 1))
        assertEquals(3, downloads.size)
        assertEquals(2, imports.size)
        assertNull(status)
    }

    @Test
    fun `a failed import waits before downloading again, unless the stops change`() {
        onImport = { throw IllegalStateException("disk full") }
        refresh("a")
        repeat(14) { refresh("a", afterMinutes = 1) }
        assertEquals(1, downloads.size)
        refresh("a", "b")
        assertEquals(2, downloads.size)
        refresh("a", "b", afterMinutes = 1)
        assertEquals(2, downloads.size)
        refresh("a", "b", afterMinutes = 14)
        assertEquals(3, downloads.size)
    }

    @Test
    fun `retries soon when offline`() {
        onDownload = { throw UnknownHostException("www.stm.info") }
        refresh("a")
        assertEquals("Timetable download failed, will retry", status)
        onDownload = { newFile("v1") to "v1" }
        assertNull(refresh("a", afterMinutes = 1))
        assertEquals(listOf("v1" to setOf("a")), imports)
    }

    @Test
    fun `an app update that stores more imports the saved file again`() {
        refresh("a")
        assertEquals(GtfsStore.VERSION, memory.importVersion)
        memory.importVersion = 1
        assertNull(refresh("a", afterMinutes = 1))
        assertEquals(2, imports.size)
        assertEquals(1, downloads.size)
    }
}
