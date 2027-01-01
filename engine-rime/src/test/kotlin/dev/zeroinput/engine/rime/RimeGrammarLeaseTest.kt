package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.PublicResourceFile
import dev.zeroinput.engine.api.PublicResourceLease
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RimeGrammarLeaseTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun onlyTheFileReferencedByTheOldGenerationCanBePinned() {
        val directories = RimeAssetInstaller.Directories(temporary.root, temporary.root)
        val grammar = temporary.newFile("wanxiang-lts-zh-hans.gram").apply { writeText("fixture") }
        val replacement = temporary.newFile("next").apply { writeText("fixture") }
        val other = Lease(replacement)
        assertNull(directories.acquireLinkedGrammar { other })
        assertEquals(1, other.closes)
        val matching = Lease(grammar)
        val pinned = directories.acquireLinkedGrammar { matching }
        assertSame(matching, pinned)
        assertEquals(0, matching.closes)
        requireNotNull(pinned).close()
        assertEquals(1, matching.closes)
    }

    @Test fun truncatedOrMissingTargetReleasesTheLeaseBeforeCoreRecovery() {
        val directories = RimeAssetInstaller.Directories(temporary.root, temporary.root)
        val grammar = temporary.newFile("wanxiang-lts-zh-hans.gram").apply { writeText("fixture") }
        val truncated = Lease(grammar)
        grammar.writeText("x")
        assertNull(directories.acquireLinkedGrammar { truncated })
        assertEquals(1, truncated.closes)
        val missing = Lease(grammar)
        assertTrue(grammar.delete())
        assertNull(directories.acquireLinkedGrammar { missing })
        assertEquals(1, missing.closes)
        assertNull(directories.acquireLinkedGrammar { null })
    }

    private class Lease(file: File) : PublicResourceLease {
        override val files = mapOf("rime/wanxiang-lts-zh-hans.gram" to
            PublicResourceFile(file.absolutePath, file.length(), "a".repeat(64)))
        var closes = 0
        override fun close() { closes++ }
    }
}
