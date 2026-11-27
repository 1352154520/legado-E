package io.legado.app.help.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

class BackupRetentionTest {
    @Test fun truncatedBackupsDoNotDisplaceAnOlderCompleteBackup() {
        val dir = Files.createTempDirectory("backup-completeness-test").toFile()
        try {
            val files = (1..3).map { day -> File(dir, backup(day)).also { file ->
                ZipOutputStream(file.outputStream()).use { zip ->
                    zip.putNextEntry(ZipEntry("config.xml"))
                    zip.write("config".toByteArray())
                    zip.closeEntry()
                }
            } }
            files[1].writeBytes(files[1].readBytes().copyOf(20))
            val removed = BackupRetention.obsolete(files, 2, files[2].name, "Pixel",
                isComplete = { BackupRetention.isCompleteArchive(it) }) { it.name }
            assertTrue(removed.isEmpty())
            assertTrue(BackupRetention.isCompleteArchive(files[0]))
            assertTrue(!BackupRetention.isCompleteArchive(files[1]))
        } finally { dir.deleteRecursively() }
    }
    private fun backup(day: Int, device: String = "Pixel") = "backup2026-11-${day.toString().padStart(2, '0')}-$device.zip"
    private fun obsolete(files: List<String>, keep: Int, current: String, device: String? = "Pixel", legacy: Boolean = false) =
        BackupRetention.obsolete(files, keep, current, device, legacy) { it }

    @Test fun retainsNewestThreeIncludingCurrentRegardlessOfListingOrder() {
        val files = listOf(backup(3), backup(1), backup(5), backup(2), backup(4))
        assertEquals(setOf(backup(1), backup(2)), obsolete(files, 3, backup(5)).toSet())
    }
    @Test fun unlimitedNeverSelectsAnythingForDeletion() {
        assertTrue(obsolete(listOf(backup(1), backup(2)), 0, backup(2)).isEmpty())
    }
    @Test fun missingNewBackupNeverPrunesAnIncompleteRemoteListing() {
        assertTrue(obsolete(listOf(backup(1), backup(2)), 1, backup(3)).isEmpty())
    }
    @Test fun ignoresOtherDevicesAndUnrelatedZipFiles() {
        val files = listOf(backup(1), backup(2), backup(1, "Tablet"), "backup-novel.zip", "novel.zip", "tmp_backup.zip")
        assertEquals(listOf(backup(1)), obsolete(files, 1, backup(2)))
    }
    @Test fun localLegacyBackupIsPrunedOnlyWhenExplicitlyIncluded() {
        val files = listOf("backup.zip", backup(2))
        assertEquals(listOf("backup.zip"), obsolete(files, 1, backup(2), legacy = true))
        assertTrue(obsolete(files, 1, backup(2)).isEmpty())
    }
    @Test fun ordersMultipleSnapshotsWithinOneDay() {
        val old = "backup2026-11-05_12-00-00-001-Pixel.zip"
        val middle = "backup2026-11-05_12-00-00-002-Pixel.zip"
        val current = "backup2026-11-05_12-00-00-003-Pixel.zip"
        assertEquals(listOf(old), obsolete(listOf(current, old, middle), 2, current))
    }
    @Test fun currentSnapshotIsProtectedEvenIfDeviceClockMovedBackwards() {
        assertEquals(listOf(backup(5)), obsolete(listOf(backup(1), backup(5)), 1, backup(1)))
    }
    @Test fun rejectsMalformedDatesAndTreatsDeviceNamesLiterally() {
        val current = backup(5, "Pixel (8)+")
        val old = backup(4, "Pixel (8)+")
        val files = listOf(current, old, "backup2026-02-30-Pixel (8)+.zip", backup(3, "Pixel 88"))
        assertEquals(listOf(old), obsolete(files, 1, current, device = "Pixel (8)+"))
    }
    @Test fun blankDeviceMatchesOnlyBackupsWithoutADeviceSuffix() {
        val current = "backup2026-11-05.zip"
        assertEquals(listOf("backup2026-11-04.zip"), obsolete(
            listOf(current, "backup2026-11-04.zip", backup(1)), 1, current, device = ""))
    }
}
