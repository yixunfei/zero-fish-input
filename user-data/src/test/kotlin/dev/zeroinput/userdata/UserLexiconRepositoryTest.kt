package dev.zeroinput.userdata

import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.security.EncryptedStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28], manifest = org.robolectric.annotation.Config.NONE)
class UserLexiconRepositoryTest {
    @Test fun clearingBlocksReentrantManagementAndSuggestionReadsUntilANewGenerationIsPublished() {
        val repo = UserLexiconRepository(MemoryStore(), TrackingExportCipher())
        repo.addPhrase("test", "sample", InputLanguage.ENGLISH)
        repo.warmUp { true }
        val lookup = repo.frequencyLookupSnapshot()
        val old = repo.generation()
        var pending = -1L
        val clear = FutureTask { repo.clear() }
        try {
            repo.warmUp {
                thread { clear.run() }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (repo.generation() == old && System.nanoTime() < deadline) Thread.yield()
                pending = repo.generation()
                assertTrue(pending != old)
                assertThrows(IllegalStateException::class.java) { repo.list() }
                assertThrows(IllegalStateException::class.java) { repo.search("tes") }
                assertThrows(IllegalStateException::class.java) { repo.suggestions("tes", 8) }
                assertThrows(IllegalStateException::class.java) { repo.frequencyLookupSnapshot() }
                false
            }
        } finally {
            clear.get(5, TimeUnit.SECONDS)
        }
        assertTrue(pending != repo.generation())
        assertTrue(lookup.frequenciesFor(listOf("sample"), InputLanguage.ENGLISH).isEmpty())
        assertThrows(IllegalStateException::class.java) {
            repo.addPhrase("late", "entry", InputLanguage.ENGLISH, expected = pending)
        }
        assertTrue(repo.list().isEmpty())
    }

    @Test fun clearDuringReadingMatchRetiresTheEntireSearchPage() {
        lateinit var repo: UserLexiconRepository
        repo = UserLexiconRepository(MemoryStore(), TrackingExportCipher()) { _, _ ->
            repo.clear()
            true
        }
        repo.addPhrase("word", "示例", InputLanguage.CHINESE)
        assertThrows(IllegalStateException::class.java) { repo.search("shi") }
        assertTrue(repo.search("").isEmpty())
    }

    @Test fun cancelledOrInterruptedDecryptionDoesNotReportAnInvalidFile() {
        for (cause in listOf(CancellationException(), InterruptedException())) {
            val cipher = object : EncryptedExportCipher by TrackingExportCipher() {
                override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray = throw cause
            }
            val repository = UserLexiconRepository(MemoryStore(), cipher)
            try {
                assertThrows(cause.javaClass) { repository.importEncrypted(byteArrayOf(1), false) }
                assertEquals(cause is InterruptedException, Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted()
            }
        }
    }

    @Test fun revocationDuringExportWipesBothBuffersAndWithholdsTheResult() {
        var current = true
        lateinit var source: ByteArray
        val encrypted = byteArrayOf(42)
        val cipher = object : EncryptedExportCipher by TrackingExportCipher() {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                source = plaintext
                current = false
                return encrypted
            }
        }
        val repository = UserLexiconRepository(MemoryStore(), cipher)
        assertThrows(IllegalStateException::class.java) { repository.exportEncrypted { current } }
        assertTrue(source.all { it == 0.toByte() })
        assertTrue(encrypted.all { it == 0.toByte() })
    }

    @Test fun clearDuringDecryptionRejectsTheOldImportBeforeParsing() {
        val plaintext = byteArrayOf(42)
        lateinit var repository: UserLexiconRepository
        val cipher = object : EncryptedExportCipher by TrackingExportCipher() {
            override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
                repository.clear()
                return plaintext
            }
        }
        repository = UserLexiconRepository(MemoryStore(), cipher)
        assertThrows(IllegalStateException::class.java) { repository.importEncrypted(byteArrayOf(1), false) }
        assertTrue(plaintext.all { it == 0.toByte() })
        assertTrue(repository.list().isEmpty())
    }

    @Test fun incompleteDeletionBlocksDecryptionUntilClearSucceeds() {
        val disk = MemoryStore().apply { failDelete = true }
        val cipher = object : EncryptedExportCipher by TrackingExportCipher() {
            var decryptions = 0
            override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
                decryptions++
                return """{"format":1,"terms":[]}""".toByteArray()
            }
        }
        val repository = UserLexiconRepository(disk, cipher)
        assertThrows(IOException::class.java) { repository.clear() }
        assertThrows(IllegalStateException::class.java) { repository.importEncrypted(byteArrayOf(1), false) }
        assertEquals(0, cipher.decryptions)
        disk.failDelete = false
        repository.clear()
        assertEquals(0, repository.importEncrypted(byteArrayOf(1), false))
        assertEquals(1, cipher.decryptions)
    }

    @Test fun expandedShortcutKeepsTheSameIdAcrossAdditionLearningAndBackupMerge() {
        val disk = MemoryStore()
        val cipher = TrackingExportCipher()
        val repository = UserLexiconRepository(disk, cipher)
        val language = InputLanguage.ENGLISH
        val first = repository.addPhrase("\u0130", "fixture", language, 4)
        repository.warmUp { true }
        disk.failWrite = true
        assertThrows(IOException::class.java) { repository.learn("i\u0307", "fixture", language, true) }
        assertTrue(repository.list().single() == first)
        assertTrue(UserLexiconRepository(disk).list().single() == first)
        disk.failWrite = false
        val repeated = repository.addPhrase("i\u0307", "fixture", language, 6)
        assertTrue(first.id == repeated.id)
        repository.learn("\u0130", "fixture", language, true)
        assertEquals(7, repository.list().single().frequency)
        repository.releaseSnapshot()
        assertEquals(7, UserLexiconRepository(disk).list().single().frequency)

        val other = UserLexiconRepository(MemoryStore(), cipher)
        other.addPhrase("i\u0307", "fixture", language, 9)
        val backup = other.exportEncrypted()
        try {
            assertEquals(1, repository.importEncrypted(backup, replace = false))
        } finally { backup.fill(0) }
        val merged = UserLexiconRepository(disk).list().single()
        assertTrue(merged.id == first.id)
        assertEquals(9, merged.frequency)
    }

    @Test fun anImportWithDuplicateExpandedKeysLeavesThePreparedAndStoredRowsAlone() {
        val disk = MemoryStore()
        val repository = UserLexiconRepository(disk, TrackingExportCipher())
        val existing = repository.addPhrase("existing", "fixture", InputLanguage.ENGLISH, 5)
        repository.warmUp { true }
        val before = disk.bytes
        val terms = listOf(existing.copy(shortcut = "\u0130"),
            existing.copy(id = java.util.UUID.randomUUID().toString(), shortcut = "i\u0307"))
        val payload = UserLexiconFormat.serialize(terms).toString().toByteArray()
        try {
            val failure = assertThrows(UserDictionaryException::class.java) {
                repository.importEncrypted(payload, replace = false)
            }
            assertEquals(UserDictionaryFailure.INVALID_FORMAT, failure.failure)
            assertTrue(repository.list().single() == existing)
            assertTrue(before === disk.bytes)
        } finally {
            payload.fill(0)
            repository.releaseSnapshot()
        }
    }

    @Test fun duplicateAfterCaseExpansionCannotOverwriteAnExistingTermOrPublishAnEdit() {
        val disk = MemoryStore()
        val repository = UserLexiconRepository(disk)
        val language = InputLanguage.ENGLISH
        repository.addPhrase("\u0130", "fixture", language, 5)
        val other = repository.addPhrase("different", "fixture", language, 2)
        val before = disk.bytes
        var publications = 0
        repository.onManagementChange = { publications++ }
        val error = assertThrows(UserDictionaryException::class.java) {
            repository.updatePhrase(other, "i\u0307", "fixture", language, 3)
        }
        assertEquals(UserDictionaryFailure.INVALID_FORMAT, error.failure)
        assertTrue(before === disk.bytes)
        assertEquals(0, publications)
        val updated = repository.updatePhrase(other, "OTHER", "fixture", language, 3)
        assertTrue(updated.id == other.id)
        assertEquals(2, UserLexiconRepository(disk).list().size)
    }

    @Test fun distinctStoredKeysDoNotRedirectLearningToTheWrongRow() {
        val disk = MemoryStore()
        val repository = UserLexiconRepository(disk)
        val language = InputLanguage.ENGLISH
        val dotted = repository.addPhrase("\u0130", "fixture", language, 4)
        val plain = repository.addPhrase("i", "fixture", language, 6)
        assertTrue(dotted.id != plain.id)
        repository.learn("I", "fixture", language, true)
        val reloaded = UserLexiconRepository(disk).list().associateBy { it.id }
        assertEquals(4, reloaded[dotted.id]?.frequency)
        assertEquals(7, reloaded[plain.id]?.frequency)
    }

    @Test fun onlyCommittedManagementChangesInvalidatePreparedCandidates() {
        val disk = MemoryStore()
        val repository = UserLexiconRepository(disk, TrackingExportCipher())
        val language = InputLanguage.ENGLISH
        var changes = 0
        repository.onManagementChange = { changes++ }
        val term = repository.addPhrase("hi", "Hello", language)
        assertEquals(1, changes)
        repository.recordUse(term.id, true)
        repository.learn("bye", "Goodbye", language, true)
        assertFalse(repository.remove(term))
        val latest = repository.search("hi").single()
        disk.failWrite = true
        assertThrows(IOException::class.java) { repository.updatePhrase(latest, "hi", "Hi", language, 3) }
        assertThrows(IOException::class.java) { repository.remove(latest) }
        disk.failWrite = false
        assertEquals(1, changes)

        val edited = repository.updatePhrase(latest, "hi", "Hi", language, 3)
        assertEquals(2, changes)
        val backup = repository.exportEncrypted()
        try {
            assertTrue(repository.remove(edited))
            assertEquals(3, changes)
            assertThrows(IllegalStateException::class.java) {
                repository.importEncrypted(backup, replace = false, isCurrent = { false })
            }
            assertEquals(3, changes)
            assertEquals(2, repository.importEncrypted(backup, replace = false))
            assertEquals(4, changes)
            assertEquals(3, repository.search("hi").single().frequency)
        } finally { backup.fill(0) }
        repository.clear()
        assertEquals(4, changes)
    }

    @Test fun `single Chinese character selections can accumulate a short code habit`() {
        val repository = UserLexiconRepository(MemoryStore())
        repeat(3) { repository.learn("c", "测", InputLanguage.CHINESE, true) }
        assertEquals(3, repository.suggestionsFor("c", InputLanguage.CHINESE, 8).single().frequency)
    }

    @Test fun `wide prefix pages preserve exact match priority and global rank`() {
        val repository = UserLexiconRepository(MemoryStore())
        for (index in 40 downTo 1) {
            repository.addPhrase("c$index", "公开$index", InputLanguage.CHINESE, index)
        }
        repository.addPhrase("c", "精确", InputLanguage.CHINESE, 1)
        val first = repository.suggestionPage("c", InputLanguage.CHINESE, 0, 3)
        val second = repository.suggestionPage("c", InputLanguage.CHINESE, 3, 3)
        val last = repository.suggestionPage("c", InputLanguage.CHINESE, 40, 3)

        assertEquals(listOf("精确", "公开40", "公开39"), first.items.map { it.text })
        assertEquals(listOf("公开38", "公开37", "公开36"), second.items.map { it.text })
        assertEquals(listOf("公开1"), last.items.map { it.text })
        assertTrue(first.hasMore && second.hasMore && !last.hasMore)
    }

    @Test fun `management pages cover every matching identity without exposing the entire list`() {
        val repository = UserLexiconRepository(MemoryStore(), readingMatches = { text, query ->
            text == "测试" && query == "ceshi"
        })
        val test = repository.addPhrase("cs", "测试", InputLanguage.CHINESE)
        assertEquals(test.id, repository.search("ce shi").single().id)
        repeat(55) { repository.addPhrase("fixture$it", "词组$it", InputLanguage.CHINESE) }
        val first = repository.searchPage("fixture")
        val second = repository.searchPage("fixture", offset = 50)
        assertEquals(50, first.items.size)
        assertTrue(first.hasMore)
        assertEquals(5, second.items.size)
        assertTrue(!second.hasMore)
        assertEquals(55, (first.items + second.items).map { it.id }.distinct().size)
    }

    @Test fun preparedPagesMatchFullRankingAcrossExactMatchesTiesAndPartialRanges() {
        val terms = List(1_507) { i ->
            val shortcut = when {
                i % 11 == 0 -> "C"
                i % 17 == 0 -> "ca"
                i % 13 == 0 -> "b"
                i % 19 == 0 -> "d"
                i % 29 == 0 -> "İ"
                else -> "Ca${i % 103}"
            }
            UserTerm("00000000-0000-0000-0000-${i.toString().padStart(12, '0')}",
                shortcut, "公开$i", if (i % 7 == 0) InputLanguage.ENGLISH else InputLanguage.CHINESE,
                1 + i * 19 % 37, (i % 9).toLong())
        }
        val disk = MemoryStore().apply { bytes = UserLexiconFormat.serialize(terms).toString().toByteArray() }
        val repository = UserLexiconRepository(disk)
        repository.warmUp { true }
        try {
            for (language in InputLanguage.entries) {
                for (prefix in listOf("c", "ca", "ca1", "ca100", "i", "i\u0307", "d", "missing")) {
                    val expected = terms.filter {
                        it.language == language && it.shortcut.lowercase(Locale.ROOT).startsWith(prefix)
                    }.sortedWith(compareByDescending<UserTerm> { it.shortcut.equals(prefix, ignoreCase = true) }
                        .thenByDescending { it.frequency }.thenByDescending { it.lastUsedEpochMillis }.thenBy { it.id })
                    for (limit in listOf(8, 50)) {
                        for (offset in 0..expected.size + limit step limit) {
                            val page = repository.suggestionPage(" $prefix ", language, offset, limit)
                            val slice = expected.drop(offset).take(limit)
                            assertTrue(slice.map { it.id } == page.items.map { it.id })
                            assertEquals(expected.size > offset + limit, page.hasMore)
                        }
                    }
                }
            }
        } finally { repository.releaseSnapshot() }
    }

    @Test fun preparedRankingChangesOnlyAfterSuccessfulWritesAndIsReleasedWithTheSession() {
        val language = InputLanguage.CHINESE
        val terms = List(256) { i ->
            UserTerm("00000000-0000-0000-0000-${i.toString().padStart(12, '0')}",
                "c$i", "公开$i", language, 1, 0)
        }
        val disk = MemoryStore().apply { bytes = UserLexiconFormat.serialize(terms).toString().toByteArray() }
        val repository = UserLexiconRepository(disk)
        repository.warmUp { true }
        fun first() = repository.suggestionsFor("c", language, 1).single().id
        val last = terms.last().id
        assertTrue(terms.first().id == first())
        disk.failWrite = true
        assertThrows(IOException::class.java) { repository.recordUse(last, true) }
        assertTrue(terms.first().id == first())
        disk.failWrite = false
        repository.recordUse(last, true)
        assertTrue(last == first())
        disk.bytes = null
        assertTrue(last == first())
        repository.releaseSnapshot()
        assertTrue(repository.suggestionsFor("c", language, 1).isEmpty())
    }

    @Test fun `failed edit leaves the prior stored weight intact and successful edit survives reload`() {
        val store = MemoryStore()
        val repository = UserLexiconRepository(store)
        val first = repository.addPhrase("cs", "测试", InputLanguage.CHINESE, 3)
        store.failWrite = true
        assertThrows(IOException::class.java) { repository.updatePhrase(first, "cs", "测试", InputLanguage.CHINESE, 9) }
        assertEquals(3, repository.list().single().frequency)
        store.failWrite = false
        repository.updatePhrase(first, "cs", "测试", InputLanguage.CHINESE, 9)
        assertEquals(9, UserLexiconRepository(store).list().single().frequency)
    }

    @Test fun `successful clear resets an earlier write failure`() {
        val store = MemoryStore()
        val repository = UserLexiconRepository(store, TrackingExportCipher())
        store.failWrite = true
        assertThrows(IOException::class.java) { repository.addPhrase("cs", "测试", InputLanguage.CHINESE) }
        assertEquals(UserDictionaryFailure.WRITE_FAILED, repository.lastWriteFailure())
        repository.clear()
        assertNull(repository.lastWriteFailure())
        assertTrue(repository.list().isEmpty())
    }

    @Test fun `management search is case independent bounded and updates the same identity`() {
        val repository = UserLexiconRepository(MemoryStore())
        val first = repository.addPhrase("cs", "测试", InputLanguage.CHINESE, 3)
        repository.addPhrase("csc", "测试词", InputLanguage.CHINESE, 1)
        assertEquals(1, repository.search("CS", limit = 1).size)
        assertEquals(setOf("测试", "测试词"), repository.search("CS").map { it.value }.toSet())
        val updated = repository.updatePhrase(first, "ceshi", "测试", InputLanguage.CHINESE, 7)
        assertEquals(first.id, updated.id)
        assertEquals(7, repository.search("ceshi").single().frequency)
        assertEquals(listOf("测试词"), repository.search("cs").map { it.value })
        repository.remove(updated)
        assertTrue(repository.search("ceshi").isEmpty())
    }

    @Test fun staleManagementActionsCannotRollBackLearningOrRemoveTheUpdatedEntry() {
        val store = MemoryStore()
        val repository = UserLexiconRepository(store)
        val language = InputLanguage.CHINESE
        val displayed = repository.addPhrase("cs", "测试", language, 3)
        repository.warmUp { true }
        repository.recordUse(displayed.id, true)
        val latest = repository.search("cs").single()
        assertEquals(4, latest.frequency)
        store.failWrite = true
        val conflict = assertThrows(UserDictionaryException::class.java) {
            repository.updatePhrase(displayed, "ceshi", "测试", language, 3)
        }
        assertEquals(UserDictionaryFailure.ENTRY_CHANGED, conflict.failure)
        assertFalse(repository.remove(displayed))
        assertNull(repository.lastWriteFailure())
        assertTrue(repository.search("cs").single() == latest)
        assertTrue(UserLexiconRepository(store).list().single() == latest)
        store.failWrite = false
        assertTrue(repository.remove(latest))
        assertTrue(UserLexiconRepository(store).list().isEmpty())
    }

    @Test fun unrelatedWritesDoNotExpireAnEditButClearingTheDictionaryDoes() {
        val repository = UserLexiconRepository(MemoryStore(), TrackingExportCipher())
        val language = InputLanguage.CHINESE
        val displayed = repository.addPhrase("cs", "测试", language)
        val generation = repository.generation()
        val other = repository.addPhrase("cc", "尝尝", language)
        val edited = repository.updatePhrase(displayed, "ceshi", "测试", language, 5, generation)
        assertTrue(repository.remove(other, generation))
        assertEquals(5, edited.frequency)
        repository.clear()
        val replacement = repository.addPhrase("ceshi", "测试", language, 5)
        assertThrows(IllegalStateException::class.java) {
            repository.updatePhrase(replacement, "cs", "测试", language, 6, generation)
        }
        assertThrows(IllegalStateException::class.java) { repository.remove(replacement, generation) }
        assertEquals(5, repository.list().single().frequency)
    }

    @Test fun `management search matches uppercase phrase text by lowercase prefix`() {
        val repository = UserLexiconRepository(MemoryStore())
        val phrase = repository.addPhrase("greet", "Hello world", InputLanguage.ENGLISH)
        assertEquals(phrase.id, repository.searchPage("hello").items.single().id)
        assertEquals(phrase.id, repository.searchPage("hello world").items.single().id)
        val apostrophe = repository.addPhrase("cant", "Can't wait", InputLanguage.ENGLISH)
        assertEquals(apostrophe.id, repository.searchPage("can't").items.single().id)
    }

    @Test fun managementSearchFindsShortcutPrefixesWhoseLowercaseChangesAtTheWordBoundary() {
        val repository = UserLexiconRepository(MemoryStore())
        val phrase = repository.addPhrase("ΟΣΑ", "fixture", InputLanguage.ENGLISH)
        for (prefix in listOf("ΟΣΑ", "ΟΣ", "οσ", "ος", "οΣ")) {
            assertEquals(phrase.id, repository.searchPage(prefix, InputLanguage.ENGLISH).items.single().id)
        }
        assertTrue(repository.searchPage("ΟΣ", InputLanguage.CHINESE).items.isEmpty())
        assertTrue(repository.searchPage("ΟΣΒ").items.isEmpty())
    }

    @Test fun managementSearchNormalizesBothSidesOfExpandingCaseMappings() {
        val repository = UserLexiconRepository(MemoryStore())
        val phrase = repository.addPhrase("city", "İstanbul", InputLanguage.ENGLISH)
        for (query in listOf("İstanbul", "İst", "i\u0307stan", "I\u0307STANBUL", "istanbul", "CITY")) {
            assertEquals(phrase.id, repository.searchPage(query).items.single().id)
        }
        assertTrue(repository.searchPage("i\u0307z").items.isEmpty())
    }

    @Test fun `invalid edit duplicate or removed target never changes stored values`() {
        val repository = UserLexiconRepository(MemoryStore(), TrackingExportCipher())
        val first = repository.addPhrase("cs", "测试", InputLanguage.CHINESE, 3)
        val second = repository.addPhrase("cs", "产生", InputLanguage.CHINESE, 1)
        assertThrows(IllegalArgumentException::class.java) {
            repository.updatePhrase(first, "cs", "测试", InputLanguage.CHINESE, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.updatePhrase(second, "cs", "测试", InputLanguage.CHINESE, 5)
        }
        assertEquals(3, repository.search("cs").first { it.id == first.id }.frequency)
        repository.clear()
        assertThrows(IllegalArgumentException::class.java) {
            repository.updatePhrase(first, "cs", "测试", InputLanguage.CHINESE, 5)
        }
        assertTrue(repository.list().isEmpty())
    }

    @Test
    fun `learning rejects malformed UTF16 before writing`() {
        val store = MemoryStore()
        val repository = UserLexiconRepository(store)
        for ((shortcut, value) in listOf("ni" to "你\uD800", "n\uDC00" to "你好")) {
            repository.learn(shortcut, value, InputLanguage.CHINESE, learningAllowed = true)
        }
        assertNull(store.bytes)
    }

    @Test
    fun `learning preserves complete supplementary Unicode pairs`() {
        val repository = UserLexiconRepository(MemoryStore())
        repository.learn("fixture", "\uD83D\uDE00", InputLanguage.ENGLISH, learningAllowed = true)
        assertEquals("\uD83D\uDE00", repository.list().single().value)
    }

    @Test fun `repeated learning survives repository reconstruction with exact frequency intact`() {
        val store = MemoryStore()
        val repository = UserLexiconRepository(store)
        repeat(3) { repository.learn("ceshi", "测试", InputLanguage.CHINESE, learningAllowed = true) }

        val reloaded = UserLexiconRepository(store)
        assertEquals(3, reloaded.suggestionsFor("ceshi", InputLanguage.CHINESE, 8).single().frequency)
        assertEquals(mapOf("测试" to 3),
            reloaded.frequencyLookupSnapshot().frequenciesFor(listOf("测试"), InputLanguage.CHINESE))
    }

    @Test
    fun `prepared frequency lookup aggregates exact values within each language and stays bounded`() {
        val repository = UserLexiconRepository(MemoryStore())
        repository.learn("ni", "世界", InputLanguage.CHINESE, learningAllowed = true)
        repository.learn("shijie", "世界", InputLanguage.CHINESE, learningAllowed = true)
        repository.learn("hello", "世界", InputLanguage.ENGLISH, learningAllowed = true)

        val lookup = repository.frequencyLookupSnapshot()

        assertEquals(mapOf("世界" to 2), lookup.frequenciesFor(listOf("世界", "界"), InputLanguage.CHINESE))
        assertEquals(mapOf("世界" to 1), lookup.frequenciesFor(listOf("世界"), InputLanguage.ENGLISH))
        val tooMany = ('a'..'j').map { "word$it" } + "世界"
        assertEquals(emptyMap<String, Int>(), lookup.frequenciesFor(tooMany, InputLanguage.CHINESE))
    }

    @Test
    fun `prepared English frequency lookup merges case variants while Chinese stays exact`() {
        val repository = UserLexiconRepository(MemoryStore())
        repository.learn("hello", "Hello", InputLanguage.ENGLISH, learningAllowed = true)
        repository.learn("hello", "hello", InputLanguage.ENGLISH, learningAllowed = true)
        repository.learn("test", "测试甲", InputLanguage.CHINESE, learningAllowed = true)
        repository.learn("test", "测试乙", InputLanguage.CHINESE, learningAllowed = true)

        val lookup = repository.frequencyLookupSnapshot()

        assertEquals(mapOf("hello" to 2, "HELLO" to 2),
            lookup.frequenciesFor(listOf("hello", "HELLO"), InputLanguage.ENGLISH))
        assertEquals(mapOf("测试甲" to 1, "测试乙" to 1),
            lookup.frequenciesFor(listOf("测试甲", "测试乙"), InputLanguage.CHINESE))
    }

    @Test
    fun `English shortcut indexing is independent of the device locale`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val repository = UserLexiconRepository(MemoryStore())
            repository.learn("I", "Istanbul", InputLanguage.ENGLISH, learningAllowed = true)

            assertEquals(listOf("Istanbul"),
                repository.suggestionPage("i", InputLanguage.ENGLISH, 0, 8).items.map { it.text })
            assertEquals(mapOf("istanbul" to 1),
                repository.frequencyLookupSnapshot().frequenciesFor(listOf("istanbul"), InputLanguage.ENGLISH))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `failed persistence is observable without exposing phrase data`() {
        val store = MemoryStore()
        val repository = UserLexiconRepository(store)
        var observed: UserDictionaryFailure? = null
        val registration = repository.addWriteFailureListener { observed = it }
        store.failWrite = true
        try {
            repository.addPhrase("hello", "hello", InputLanguage.ENGLISH)
        } catch (_: Exception) {
            // The caller still receives the original storage failure.
        } finally {
            registration.close()
        }
        assertEquals(UserDictionaryFailure.WRITE_FAILED, observed)
        assertTrue(repository.list().isEmpty())
    }

    @Test
    fun `failed clear still attempts export key deletion and blocks until retry`() {
        val store = MemoryStore()
        val cipher = TrackingExportCipher()
        val repository = UserLexiconRepository(store, cipher)
        repository.addPhrase("hello", "hello", InputLanguage.ENGLISH)
        store.failDelete = true

        assertThrows(IOException::class.java) { repository.clear() }
        assertEquals(1, store.deleteAttempts)
        assertEquals(1, cipher.deleteAttempts)
        assertThrows(IllegalStateException::class.java) { repository.list() }

        store.failDelete = false
        repository.clear()
        assertEquals(2, store.deleteAttempts)
        assertEquals(2, cipher.deleteAttempts)
        assertTrue(repository.list().isEmpty())
    }

    @Test fun `export key query failure makes clear fail closed until explicit retry`() {
        val cipher = TrackingExportCipher().apply { failQuery = true }
        val repository = UserLexiconRepository(MemoryStore(), cipher)
        assertThrows(IOException::class.java) { repository.clear() }
        assertThrows(IllegalStateException::class.java) { repository.list() }
        cipher.failQuery = false
        repository.clear()
        assertEquals(1, cipher.deleteAttempts)
        assertTrue(repository.list().isEmpty())
    }

    @Test fun encryptedImportChecksCiphertextPlaintextAndCancellationBeforeStorage() {
        val store = MemoryStore()
        val repository = UserLexiconRepository(store, TrackingExportCipher())
        for (size in listOf(MAX_LEXICON_BACKUP_BYTES + 1, UserLexiconFormat.MAX_IMPORT_BYTES + 1)) {
            assertEquals(UserDictionaryFailure.IMPORT_TOO_LARGE, assertThrows(UserDictionaryException::class.java) {
                repository.importEncrypted(ByteArray(size), false)
            }.failure)
        }
        val json = """{"format":1,"terms":[]}""".toByteArray()
        var checks = 0
        assertThrows(IllegalStateException::class.java) { repository.importEncrypted(json, false) { ++checks == 1 } }
        assertNull(store.bytes)
    }

    @Test fun fullPlaintextBudgetRoundTripsWithEnvelopeOverhead() {
        val terms = (0 until 12_000).map { i ->
            UserTerm(java.util.UUID(0, i.toLong()).toString(), "key$i", "z", InputLanguage.ENGLISH, 1, 0L)
        }
        var remaining = UserLexiconFormat.MAX_IMPORT_BYTES - UserLexiconFormat.serialize(terms).toString().toByteArray().size
        val filled = terms.map { term ->
            val triples = minOf(127, remaining / 3)
            val singles = minOf(127 - triples, remaining - 3 * triples)
            remaining -= 3 * triples + singles
            term.copy(value = "z" + "汉".repeat(triples) + "x".repeat(singles))
        }
        assertEquals(0, remaining)
        val source = MemoryStore().apply { bytes = UserLexiconFormat.serialize(filled).toString().toByteArray() }
        val cipher = object : EncryptedExportCipher by TrackingExportCipher() {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray) = byteArrayOf(1) + plaintext
            override fun decrypt(payload: ByteArray, associatedData: ByteArray) = payload.copyOfRange(1, payload.size)
        }
        val backup = UserLexiconRepository(source, cipher).exportEncrypted()
        assertEquals(UserLexiconFormat.MAX_IMPORT_BYTES + 1, backup.size)
        val restored = UserLexiconRepository(MemoryStore(), cipher)
        assertEquals(filled.size, restored.importEncrypted(backup, false))
        assertEquals(filled.map { it.shortcut to it.value }.toMap(), restored.list().associate { it.shortcut to it.value })
    }

    @Test fun revokedLearningAtPublicationPreservesFileAndFrequency() {
        var current = true
        val disk = MemoryStore()
        val guarded = object : EncryptedStore by disk {
            override fun writeGuarded(plaintext: ByteArray, beforeCommit: () -> Unit) {
                current = false
                try { beforeCommit(); disk.write(plaintext) } finally { plaintext.fill(0) }
            }
        }
        val repo = UserLexiconRepository(guarded)
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            repo.learnIfCurrent("public", "public", InputLanguage.ENGLISH) { current }
        }
        assertNull(disk.bytes)
        assertNull(repo.lastWriteFailure())
    }

    @Test fun manualAdditionFromBeforeClearCannotPopulateNewDictionary() {
        val disk = MemoryStore()
        val repo = UserLexiconRepository(disk, TrackingExportCipher())
        val beforeClear = repo.generation()
        repo.clear()
        assertThrows(IllegalStateException::class.java) {
            repo.addPhrase("a", "A", InputLanguage.ENGLISH, expected = beforeClear)
        }
        assertNull(disk.bytes)
    }

    @Test fun releasedSessionAndManagementReadsDoNotRetainPrivateRows() {
        val disk = MemoryStore()
        val repo = UserLexiconRepository(disk)
        repo.addPhrase("a", "A", InputLanguage.ENGLISH)
        repo.warmUp { true }
        disk.bytes = null
        assertEquals("A", repo.list().single().value)
        repo.releaseSnapshot()
        assertTrue(repo.list().isEmpty())
        repo.addPhrase("b", "B", InputLanguage.ENGLISH)
        disk.bytes = null
        assertTrue(repo.list().isEmpty())
    }

    private class MemoryStore : EncryptedStore {
        var bytes: ByteArray? = null
        var failWrite = false
        var failDelete = false
        var deleteAttempts = 0
        override fun read(): ByteArray? = bytes?.copyOf()
        override fun write(plaintext: ByteArray) {
            if (failWrite) throw java.io.IOException("write failed")
            bytes = plaintext.copyOf()
        }
        override fun delete(deleteKey: Boolean) {
            deleteAttempts += 1
            if (failDelete) throw java.io.IOException("delete failed")
            bytes = null
        }
    }

    private class TrackingExportCipher : EncryptedExportCipher {
        var deleteAttempts = 0
        var failQuery = false
        override fun hasKey(): Boolean {
            if (failQuery) throw IOException("Fixture provider unavailable")
            return true
        }
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = plaintext.copyOf()
        override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray = payload.copyOf()
        override fun deleteKey() { deleteAttempts += 1 }
    }
}
