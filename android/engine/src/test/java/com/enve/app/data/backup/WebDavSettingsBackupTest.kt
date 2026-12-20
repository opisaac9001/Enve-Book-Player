package com.enve.app.data.backup

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavSettingsBackupTest {
    @Test
    fun folderStaysUnderConfiguredRoot() {
        assertEquals(
            "https://dav.example.test/remote.php/dav/files/me/Enve%20Backups/",
            WebDavSettingsBackup.backupFolder("https://dav.example.test/remote.php/dav/files/me").toString(),
        )
        assertEquals(
            "https://dav.example.test/Enve%20Backups/",
            WebDavSettingsBackup.backupFolder("https://dav.example.test/").toString(),
        )
    }

    @Test
    fun folderRejectsEmbeddedCredentials() {
        assertThrows(IllegalArgumentException::class.java) {
            WebDavSettingsBackup.backupFolder("https://user:secret@dav.example.test/")
        }
    }

    @Test
    fun fileNamesAreDatedPerDeviceAndDistinctPerSecond() {
        val first = WebDavSettingsBackup.fileName("a1b2c3d4e5f6", 1_766_102_400_000)
        val second = WebDavSettingsBackup.fileName("a1b2c3d4e5f6", 1_766_102_401_000)
        val otherDevice = WebDavSettingsBackup.fileName("ffffffffffff", 1_766_102_400_000)
        assertEquals("Enve-Backup_Android-a1b2c3d4e5f6_2025-12-19T000000Z.json", first)
        assertNotEquals(first, second)
        assertNotEquals(first, otherDevice)
        assertEquals(1_766_102_400_000, WebDavSettingsBackup.createdAt(first))
    }

    @Test
    fun fileNameRejectsUnsafeDeviceIds() {
        assertThrows(IllegalArgumentException::class.java) { WebDavSettingsBackup.fileName("../x", 0) }
        assertNull(WebDavSettingsBackup.createdAt("../Enve-Backup_Android-a1_2025-12-19T000000Z.json"))
    }

    @Test
    fun originComparesSchemeHostAndPort() {
        val folder = "https://dav.example.test/Enve%20Backups/".toHttpUrl()
        assertTrue(WebDavSettingsBackup.sameOrigin(folder, "https://dav.example.test/other".toHttpUrl()))
        assertFalse(WebDavSettingsBackup.sameOrigin(folder, "http://dav.example.test/Enve%20Backups/".toHttpUrl()))
        assertFalse(WebDavSettingsBackup.sameOrigin(folder, "https://dav.example.test:8443/Enve%20Backups/".toHttpUrl()))
        assertFalse(WebDavSettingsBackup.sameOrigin(folder, "https://evil.example.test/Enve%20Backups/".toHttpUrl()))
    }

    @Test
    fun listingKeepsOnlySameOriginBackupsInFolderNewestFirst() {
        val folder = WebDavSettingsBackup.backupFolder("https://dav.example.test/dav")
        val listed = WebDavSettingsBackup.listedBackups(
            folder,
            listOf(
                "https://dav.example.test/dav/Enve%20Backups/",
                "https://dav.example.test/dav/Enve%20Backups/Enve-Backup_iPhone-aa11_2025-12-18T080000Z.json",
                "https://dav.example.test/dav/Enve%20Backups/Enve-Backup_Android-bb22_2025-12-19T090000Z.json",
                "https://dav.example.test/dav/Enve%20Backups/notes.txt",
                "https://dav.example.test/dav/elsewhere/Enve-Backup_Android-cc33_2025-12-20T090000Z.json",
                "https://evil.example.test/dav/Enve%20Backups/Enve-Backup_Android-dd44_2025-12-21T090000Z.json",
            ),
        )
        assertEquals(
            listOf(
                "Enve-Backup_Android-bb22_2025-12-19T090000Z.json",
                "Enve-Backup_iPhone-aa11_2025-12-18T080000Z.json",
            ),
            listed.map { it.name },
        )
    }

    @Test
    fun automaticBackupRunsOncePerDayOnWifi() {
        assertTrue(WebDavSettingsBackup.isDue(automatic = true, onWifi = true, lastAttemptDay = "2026-12-18", today = "2026-12-19"))
        assertTrue(WebDavSettingsBackup.isDue(automatic = true, onWifi = true, lastAttemptDay = null, today = "2026-12-19"))
        assertFalse(WebDavSettingsBackup.isDue(automatic = true, onWifi = true, lastAttemptDay = "2026-12-19", today = "2026-12-19"))
        assertFalse(WebDavSettingsBackup.isDue(automatic = true, onWifi = false, lastAttemptDay = null, today = "2026-12-19"))
        assertFalse(WebDavSettingsBackup.isDue(automatic = false, onWifi = true, lastAttemptDay = null, today = "2026-12-19"))
    }
}
