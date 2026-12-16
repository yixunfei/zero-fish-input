package dev.zeroinput.languagepack

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagePackDirectoryReplacementTest {
    @Test fun `an incomplete directory listing aborts recovery for both types of staged change`() = withDirectories { root ->
        val unavailable = object : File(root.path) {
            override fun listFiles(): Array<File>? = null
        }
        assertThrows(java.io.IOException::class.java) { LanguagePackDirectoryReplacement.recover(unavailable) }
        assertThrows(java.io.IOException::class.java) {
            LanguagePackRemoval.recover(unavailable, { error("No manifest") }) { false }
        }
    }

    @Test fun `startup recovers a moved original and removes a superseded backup`() = withDirectories { root ->
        val moved = File(root, ".v1.backup-123").apply { mkdir() }
        File(moved, "dictionary.txt").writeText("original")
        val superseded = File(root, ".v2.backup-456").apply { mkdir() }
        val active = File(root, "v2").apply { mkdir() }
        File(active, "dictionary.txt").writeText("replacement")
        val unrelated = File(root, ".keep").apply { mkdir() }

        LanguagePackDirectoryReplacement.recover(root)

        assertEquals("original", File(root, "v1/dictionary.txt").readText())
        assertEquals("replacement", File(active, "dictionary.txt").readText())
        assertFalse(moved.exists())
        assertFalse(superseded.exists())
        assertTrue(unrelated.exists())
    }

    @Test fun `only versions with surviving backups stay blocked until cleanup succeeds`() = withDirectories { root ->
        val active = File(root, "v1").apply { mkdir() }
        val backup = object : File(root, ".v1.backup--123") {
            override fun delete() = false
        }.apply { mkdir() }
        File(backup, "dictionary.txt").writeText("old")
        File(active, "dictionary.txt").writeText("current")
        val other = File(root, "v2").apply { mkdir() }
        val disposable = File(root, ".v2.backup-456").apply { mkdir() }
        val parent = object : File(root.path) {
            override fun listFiles() = arrayOf(active, backup, other, disposable)
        }

        assertEquals(setOf("v1"), LanguagePackDirectoryReplacement.recover(parent))
        assertTrue(backup.isDirectory)
        assertFalse(disposable.exists())
        assertEquals("current", File(active, "dictionary.txt").readText())
        assertTrue(LanguagePackDirectoryReplacement.recover(root).isEmpty())
        assertFalse(backup.exists())
        assertTrue(active.isDirectory && other.isDirectory)
    }

    @Test fun `failure moving the installed directory preserves the original package`() = withDirectories { root ->
        val destination = FailingRename(File(root, "installed").path).apply { mkdir() }
        File(destination, "dictionary.txt").writeText("original")
        val staging = File(root, "staging").apply { mkdir() }
        File(staging, "dictionary.txt").writeText("replacement")

        assertThrows(IllegalArgumentException::class.java) {
            LanguagePackDirectoryReplacement.replace(staging, destination)
        }

        assertEquals("original", File(destination, "dictionary.txt").readText())
        assertEquals("replacement", File(staging, "dictionary.txt").readText())
        assertEquals(2, checkNotNull(root.listFiles()).size)
    }

    @Test fun `failed activation restores the previous package`() = withDirectories { root ->
        val destination = File(root, "installed").apply { mkdir() }
        File(destination, "dictionary.txt").writeText("original")
        val staging = FailingRename(File(root, "staging").path).apply { mkdir() }
        File(staging, "dictionary.txt").writeText("replacement")

        assertThrows(IllegalArgumentException::class.java) {
            LanguagePackDirectoryReplacement.replace(staging, destination)
        }

        assertEquals("original", File(destination, "dictionary.txt").readText())
        assertEquals("replacement", File(staging, "dictionary.txt").readText())
        assertEquals(2, checkNotNull(root.listFiles()).size)
    }

    @Test fun `successful replacement activates the new package and removes the backup`() = withDirectories { root ->
        val destination = File(root, "installed").apply { mkdir() }
        File(destination, "dictionary.txt").writeText("original")
        val staging = File(root, "staging").apply { mkdir() }
        File(staging, "dictionary.txt").writeText("replacement")

        LanguagePackDirectoryReplacement.replace(staging, destination)

        assertEquals("replacement", File(destination, "dictionary.txt").readText())
        assertFalse(staging.exists())
        assertEquals(listOf(destination), root.listFiles().orEmpty().toList())
    }

    @Test fun `uninstall state failure restores intact directory and restart respects commit record`() = withDirectories { root ->
        val destination = File(root, "v1").apply { mkdir() }
        File(destination, "dictionary.txt").writeText("original")
        assertThrows(IllegalStateException::class.java) { LanguagePackRemoval.remove(destination) { error("fixture") } }
        assertEquals("original", File(destination, "dictionary.txt").readText())
        for (version in listOf("v1", "v1.backup-123")) {
            val active = File(root, version).apply { mkdir() }
            File(active, "dictionary.txt").writeText("original")
            for (registered in listOf(true, false)) {
                assertThrows(SimulatedProcessStop::class.java) {
                    LanguagePackRemoval.remove(active) { throw SimulatedProcessStop() }
                }
                LanguagePackRemoval.recover(root, { error("Unambiguous stage") }) { it == version && registered }
                LanguagePackDirectoryReplacement.recover(root)
                assertEquals(registered, active.exists())
                if (registered) assertEquals("original", File(active, "dictionary.txt").readText())
                assertEquals(if (registered) listOf(active) else emptyList(), root.listFiles().orEmpty().toList())
            }
        }
    }

    @Test fun `recovery identifies both owners of the older ambiguous stage name`() = withDirectories { root ->
        for (owner in listOf("remove-v1", "v1.backup-123")) {
            val staged = File(root, ".remove-v1.backup-123").apply { mkdir() }
            File(staged, "version").writeText(owner)
            LanguagePackRemoval.recover(root, { File(it, "version").readText() }) { it == owner }
            LanguagePackDirectoryReplacement.recover(root)
            val restored = File(root, owner)
            assertEquals(owner, File(restored, "version").readText())
            assertTrue(restored.deleteRecursively())
        }
    }

    @Test fun `committed removal awaiting cleanup only blocks reinstalling that version`() = withDirectories { root ->
        val retained = object : File(root, ".!remove-v1") {
            override fun delete() = false
        }.apply { mkdir() }
        File(retained, "dictionary.txt").writeText("old")
        val interrupted = File(root, ".!remove-v2").apply { mkdir() }
        val parent = object : File(root.path) {
            override fun listFiles() = arrayOf(retained, interrupted)
        }
        val blocked = LanguagePackRemoval.recover(parent, { error("Unambiguous stage") }) { it == "v2" }
        assertEquals(setOf("v1"), blocked)
        assertTrue(retained.isDirectory)
        assertFalse(File(root, "v1").exists())
        assertTrue(File(root, "v2").isDirectory)
        assertTrue(LanguagePackRemoval.recover(root, { error("Unambiguous stage") }) { false }.isEmpty())
        assertFalse(retained.exists())
    }

    @Test fun `an ambiguous removal cannot become a backup after partial cleanup`() = withDirectories { root ->
        val staged = File(root, ".remove-v1.backup-123").apply { mkdir() }
        val version = "v1.backup-123"
        // An existing stage prevents moving the legacy one into an unambiguous location.
        val conflict = File(root, ".!remove-$version").apply { mkdir() }
        File(staged, "version").writeText(version)
        val parent = object : File(root.path) {
            override fun listFiles() = arrayOf(staged, conflict)
        }
        assertThrows(IllegalStateException::class.java) {
            LanguagePackRemoval.recover(parent, { File(it, "version").readText() }) { false }
        }
        assertEquals(version, File(staged, "version").readText())
        assertTrue(conflict.delete())
        assertTrue(LanguagePackRemoval.recover(root, { File(it, "version").readText() }) { false }.isEmpty())
        LanguagePackDirectoryReplacement.recover(root)
        assertTrue(checkNotNull(root.listFiles()).isEmpty())
    }

    private class SimulatedProcessStop : Error()

    private fun withDirectories(test: (File) -> Unit) {
        val root = Files.createTempDirectory("pack-replacement").toFile()
        try { test(root) } finally { assertTrue(root.deleteRecursively()) }
    }

    private class FailingRename(path: String) : File(path) {
        override fun renameTo(dest: File): Boolean = false
    }
}
