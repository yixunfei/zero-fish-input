package dev.zeroinput.userdata

import dev.zeroinput.ai.api.*
import dev.zeroinput.security.EncryptedStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AiCommitGuardTest {
    private class StagedStore : EncryptedStore {
        var current = true
        var revokeBeforeCommit = false
        var revokeAfterCommit = false
        var committed: ByteArray? = null
        var staged: ByteArray? = null
        override fun read() = committed?.copyOf()
        override fun write(plaintext: ByteArray) = writeGuarded(plaintext) {}
        override fun writeGuarded(plaintext: ByteArray, beforeCommit: () -> Unit) {
            staged = plaintext
            if (revokeBeforeCommit) current = false
            beforeCommit()
            committed = plaintext.copyOf()
            if (revokeAfterCommit) current = false
        }
        override fun delete(deleteKey: Boolean) { committed = null }
    }

    private fun verify(save: (StagedStore, Long) -> Unit) {
        val store = StagedStore()
        save(store, 0)
        val original = checkNotNull(store.committed)
        store.revokeBeforeCommit = true
        assertThrows(IllegalStateException::class.java) { save(store, 1) }
        assertSame(original, store.committed)
        assertTrue(checkNotNull(store.staged).all { it == 0.toByte() })
        store.current = true
        store.revokeBeforeCommit = false
        store.revokeAfterCommit = true
        save(store, 1)
        assertFalse(store.current)
        assertNotSame(original, store.committed)
        assertTrue(checkNotNull(store.staged).all { it == 0.toByte() })
    }

    @Test fun contexts() = verify { store, revision ->
        AiContextLibraryRepository(store).write(revision, AiContextLibrary()) { store.current }
    }

    @Test fun skills() = verify { store, revision ->
        AiSkillRepository(store).write(revision, AiSkillLibrary()) { store.current }
    }

    @Test fun connections() = verify { store, revision ->
        AiConnectionRepository(store).write(revision, AiConnectionLibrary()) { store.current }
    }

    @Test fun conversationSaves() = verify { store, revision ->
        AiConversationRepository(store).upsert(AiConversation(title = "fixture $revision")) { store.current }
    }

    @Test fun revokedRenameAndDeleteKeepTheOriginalConversation() {
        val store = StagedStore()
        val repository = AiConversationRepository(store)
        val original = AiConversation(title = "fixture")
        repository.upsert(original)
        store.revokeBeforeCommit = true
        val target = repository.listSummaries().single()
        assertThrows(IllegalStateException::class.java) { repository.rename(target, "next") { store.current } }
        store.current = true
        assertThrows(IllegalStateException::class.java) { repository.delete(target) { store.current } }
        assertEquals(original, repository.find(original.id))
    }
}
