package io.legado.app.help.storage

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.io.File
import java.util.zip.ZipFile

/** Select only recognized backups owned by this device, after the new one is visible. */
object BackupRetention {
    fun isCompleteArchive(file: File): Boolean = runCatching {
        ZipFile(file).use { it.entries().hasMoreElements() }
    }.getOrDefault(false)

    fun <T> obsolete(
        files: List<T>,
        keep: Int,
        currentName: String,
        deviceName: String?,
        includeLegacyLocal: Boolean = false,
        isComplete: (T) -> Boolean = { true },
        name: (T) -> String
    ): List<T> {
        if (keep <= 0) return emptyList()
        val suffix = deviceName?.takeIf { it.isNotBlank() }?.let { "-${Regex.escape(it)}" } ?: ""
        val pattern = Regex("^backup(\\d{4}-\\d{2}-\\d{2})(_\\d{2}-\\d{2}-\\d{2}-\\d{3})?$suffix\\.zip$")
        val formatter = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS", Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val candidates = files.mapNotNull { file ->
            val fileName = name(file)
            if (includeLegacyLocal && fileName == "backup.zip") {
                return@mapNotNull if (isComplete(file)) file to Long.MIN_VALUE else null
            }
            val match = pattern.matchEntire(fileName) ?: return@mapNotNull null
            val stamp = match.groupValues[1] + match.groupValues[2].ifEmpty { "_00-00-00-000" }
            val position = ParsePosition(0)
            val date = formatter.parse(stamp, position) ?: return@mapNotNull null
            if (position.index != stamp.length) return@mapNotNull null
            if (!isComplete(file)) return@mapNotNull null
            file to date.time
        }
        // A partial/eventually-consistent remote listing must never trigger deletion.
        if (candidates.none { name(it.first) == currentName }) return emptyList()
        return candidates.filter { name(it.first) != currentName }
            .sortedByDescending { it.second }.drop(keep - 1).map { it.first }
    }
}
