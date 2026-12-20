package dev.zeroinput.languagepack

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagePackStagingCleanupTest {
    @Test fun failedStagingDeletionIsReportedAndLeavesTheDirectoryForRetry() {
        val root = Files.createTempDirectory("pack-staging").toFile()
        val staging = File(root, "fixture--1").apply { mkdirs() }
        try {
            assertThrows(IOException::class.java) {
                deleteLanguagePackStagingDirectory(staging) { false }
            }
            assertTrue(staging.isDirectory)
        } finally {
            root.deleteRecursively()
        }
    }
}
