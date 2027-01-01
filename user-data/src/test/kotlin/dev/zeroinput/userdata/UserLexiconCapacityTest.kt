package dev.zeroinput.userdata

import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.security.EncryptedStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class UserLexiconCapacityTest {
    @Test fun learningAtTheTermLimitReportsOneFailureAndRecoversWhenSpaceIsFreed() {
        val language = InputLanguage.CHINESE
        val terms = List(UserLexiconFormat.MAX_TERMS) { index ->
            UserTerm(java.util.UUID(0, index.toLong()).toString(), "word$index", "词", language, 2, 1L)
        }
        val store = object : EncryptedStore {
            var bytes = UserLexiconFormat.serialize(terms).toString().toByteArray()
            var writes = 0
            override fun read() = bytes.copyOf()
            override fun write(plaintext: ByteArray) { writes++; bytes = plaintext.copyOf() }
            override fun delete(deleteKey: Boolean) = Unit
        }
        assertTrue(store.bytes.size < UserLexiconFormat.MAX_IMPORT_BYTES)
        val repository = UserLexiconRepository(store)
        repository.warmUp { true }
        val notices = mutableListOf<UserDictionaryFailure>()
        repository.addWriteFailureListener { notices += it }.use {
            var checks = 0
            repository.learnIfCurrent("new", "新", language) { ++checks == 1 }
            assertNull(repository.lastWriteFailure())
            assertTrue(notices.isEmpty())
            repeat(3) { repository.learn("new", "新", language, learningAllowed = true) }
            assertEquals(listOf(UserDictionaryFailure.CAPACITY_EXCEEDED), notices)
            assertEquals(UserDictionaryFailure.CAPACITY_EXCEEDED, repository.lastWriteFailure())
            assertEquals(0, store.writes)
            assertTrue(repository.search("new").isEmpty())
            assertTrue(repository.remove(terms.first()))
            assertNull(repository.lastWriteFailure())
            repository.learn("new", "新", language, learningAllowed = true)
            assertEquals(1, repository.search("new").single().frequency)
            assertEquals(2, store.writes)
            assertEquals(1, notices.size)
        }
    }

    @Test fun serializedCapacityFailureDoesNotBecomeAStorageFailureOrOverwriteData() {
        val terms = List(12_000) { index ->
            UserTerm("00000000-0000-0000-0000-${index.toString().padStart(12, '0')}",
                "fixture$index", "界".repeat(UserPhraseLimits.MAX_VALUE_LENGTH), InputLanguage.CHINESE, 1, 1L)
        }
        val original = UserLexiconFormat.serialize(terms).toString().toByteArray()
        assertTrue(original.size > UserLexiconFormat.MAX_IMPORT_BYTES)
        val store = object : EncryptedStore {
            override fun read() = original.copyOf()
            override fun write(plaintext: ByteArray) { error("Capacity rejection must happen before storage") }
            override fun delete(deleteKey: Boolean) = Unit
        }
        val repository = UserLexiconRepository(store)
        var failures = 0
        repository.addWriteFailureListener { failures++ }.use {
            val error = assertThrows(UserDictionaryException::class.java) {
                repository.addPhrase("new", "公开样例", InputLanguage.CHINESE)
            }
            assertEquals(UserDictionaryFailure.CAPACITY_EXCEEDED, error.failure)
        }
        assertNull(repository.lastWriteFailure())
        assertEquals(0, failures)
        assertEquals(terms.size, repository.list().size)

        val notices = mutableListOf<UserDictionaryFailure>()
        repository.addWriteFailureListener { notices += it }.use {
            repeat(3) { repository.learn("public", "公开样例", InputLanguage.CHINESE, learningAllowed = true) }
        }
        assertEquals(listOf(UserDictionaryFailure.CAPACITY_EXCEEDED), notices)
        assertEquals(UserDictionaryFailure.CAPACITY_EXCEEDED, repository.lastWriteFailure())
        assertEquals(terms.size, repository.list().size)
    }
}
