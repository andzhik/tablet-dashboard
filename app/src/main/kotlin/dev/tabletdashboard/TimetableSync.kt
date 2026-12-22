package dev.tabletdashboard

import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

/** What the last timetable import contained, so it only reruns when something changed. */
interface TimetableMemory {
    var gtfsEtag: String?
    var gtfsCheckedAt: Long
    var importedStops: Set<String>?
    var importVersion: Int
}

/** Keeps the local timetable up to date: checks STM once a day, and imports again when the stops change. */
class TimetableSync(
    private val zip: File,
    private val memory: TimetableMemory,
    /** Returns the new file and its ETag, or null when it still matches the given ETag. */
    private val download: (String?) -> Pair<File, String?>?,
    private val import: (File, Set<String>) -> Unit,
    private val status: (String?) -> Unit,
) {
    private var failedAt = 0L
    private var failedFor: Set<String>? = null

    /** Throws when something failed, after importing whatever it could. */
    fun refresh(now: Long, wanted: Set<String>) {
        val importNeeded = memory.importedStops != wanted || memory.importVersion != GtfsStore.VERSION
        val checkDue = !zip.exists() || now - memory.gtfsCheckedAt !in 0 until CHECK_MS
        if (!importNeeded && !checkDue) return
        // A new choice of stops is tried straight away, but only once.
        if (wanted == failedFor && now - failedAt in 0 until RETRY_MS) return

        try {
            var downloadError: IOException? = null
            val downloaded = if (!checkDue) null else try {
                download(memory.gtfsEtag.takeIf { zip.exists() })
            } catch (e: IOException) {
                // The saved timetable still has the new stops.
                if (!importNeeded || !zip.exists()) throw e
                downloadError = e
                null
            }
            if (downloaded != null || importNeeded) {
                status("Reading the timetable…")
                val source = downloaded?.first ?: zip
                import(source, wanted)
                if (downloaded != null) {
                    check(source.renameTo(zip)) { "Could not save the timetable" }
                    memory.gtfsEtag = downloaded.second
                }
                memory.importedStops = wanted
                memory.importVersion = GtfsStore.VERSION
            }
            downloadError?.let { throw it }
            if (checkDue) memory.gtfsCheckedAt = now
            failedFor = null
            status(null)
        } catch (e: Exception) {
            // Being offline costs nothing to retry, unlike another large download.
            failedFor = wanted.takeUnless { isOffline(e) }
            failedAt = now
            status(if (zip.exists()) "Timetable update failed, using the previous one" else "Timetable download failed, will retry")
            throw e
        }
    }

    private fun isOffline(e: Exception) = e is UnknownHostException || e is ConnectException || e is NoRouteToHostException

    private companion object {
        const val CHECK_MS = 24 * 3_600_000L
        const val RETRY_MS = 15 * 60_000L
    }
}
