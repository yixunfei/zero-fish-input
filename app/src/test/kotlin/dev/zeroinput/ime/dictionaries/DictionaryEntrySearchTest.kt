package dev.zeroinput.ime.dictionaries

import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.DictionaryEdit
import dev.zeroinput.userdata.DictionaryEditRepository
import dev.zeroinput.userdata.DictionaryWord
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class DictionaryEntrySearchTest {
    private val id = "fixture"
    private val edits = DictionaryEditRepository(MemoryStore())
    private var originalReads = 0

    @Test fun resultGenerationBelongsToTheReadAndIsRevokedByEvenAnUnfinishedReset() {
        val original = DictionaryWord("词", "ci", 1)
        val search = search(listOf(original))
        val old = search.search(id, "", 0, false)
        assertEquals(edits.generation(), old.generation)
        assertThrows(CancellationException::class.java) {
            edits.reset(id) { edits.generation() == old.generation }
        }
        val fresh = search.search(id, "", 0, false)
        assertNotEquals(old.generation, fresh.generation)
        val change = old.entries.single().entry.copy(replacement = original.copy(weight = 5))
        assertThrows(CancellationException::class.java) { edits.save(change, old.generation) }
        edits.save(change, fresh.generation)
        assertEquals(listOf(change), edits.read().entries)
        val interrupted = DictionaryEntrySearch({ _, consume ->
            edits.reset(id)
            "---\nname: fixture\n...\n词\tci\t1\n".byteInputStream().use(consume)
        }, edits)
        assertThrows(CancellationException::class.java) { interrupted.search(id, "", 0, false) }
    }

    @Test fun searchUsesSavedPinyinSpellingRulesForLocalAndPublicRowsAndKeepsLiteralMatches() {
        val added = DictionaryEdit(id, null, DictionaryWord("女儿", "nv er", 1))
        edits.save(added)
        val publicRow = DictionaryWord("女儿节", "nv er jie", 2)
        val literal = DictionaryWord("编号12345", "bian hao", 3)
        val search = search(listOf(publicRow, literal))
        for (spelling in listOf("nv3 er2", "nǚ ér", "nu: er", "NÜER", "nv er")) {
            val rows = search.search(id, spelling, 0, false).entries
            assertEquals(listOf(added.replacement, publicRow), rows.map { it.entry.replacement })
        }
        assertEquals(literal, search.search(id, "12345", 0, false).entries.single().entry.original)
        assertTrue(search.search(id, "555", 0, false).entries.isEmpty())
        assertEquals(3, search.search(id, "", 0, false).entries.size)
    }

    @Test fun mergedOffsetsCanReachTheLastLocalPageBeyondThePublicLimit() {
        val search = search(listOf(DictionaryWord("公开词", "gong kai ci", 1)))
        assertFalse(search.search(id, "", 5_000_040, false).hasMore)
        assertThrows(IllegalArgumentException::class.java) { search.search(id, "", 5_020_001, false) }
    }

    @Test fun unsupportedPublicRowsDoNotHideOtherMatchesOrCountTowardsPages() {
        val source = "---\nname: fixture\n...\n👩‍💻\tma\t1\n  \tci\t2\n" +
            (1..41).joinToString("") { "word$it\tci\t1\n" }
        val search = DictionaryEntrySearch({ _, consume -> source.byteInputStream().use(consume) }, edits)
        assertEquals("word41", search.search(id, "", 40, false).entries.single().entry.original?.text)
        assertEquals(1, search.search(id, "word41", 0, false).entries.size)
        assertTrue(search.search(id, "👩", 0, false).entries.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { DictionaryWord("👩‍💻", "ma", 1) }
    }

    @Test fun retainedEditsRemainSearchableWhenRedownloadRemovesTheirOriginals() {
        val removed = DictionaryWord("旧词", "jiu ci", 1)
        val replacement = DictionaryWord("修改词", "xiu gai ci", 30)
        val change = DictionaryEdit(id, removed, replacement)
        edits.save(change)
        val search = search(listOf(DictionaryWord("新词", "xin ci", 2)))

        assertTrue(search.search(id, "修改词", 0, false).entries.single().displayedEdit == change)
        assertTrue(search.search(id, "XIUGAI", 0, false).entries.single().displayedEdit == change)
        assertEquals(2, search.search(id, "", 0, false).entries.size)
        edits.undo(change)
        assertTrue(search.search(id, "修改词", 0, false).entries.isEmpty())
    }

    @Test fun localChangesAndPublicRowsSharePagesWithoutRepeatingEditedOriginals() {
        val originals = (0 until 85).map { DictionaryWord("公开词$it", "gong kai ci", it) }
        val changed = DictionaryEdit(id, originals.first(), originals.first().copy(text = "修改词", weight = 100))
        val deleted = DictionaryEdit(id, originals[40], null)
        val added = DictionaryEdit(id, null, DictionaryWord("新增词", "xin zeng ci", 20))
        listOf(changed, deleted, added).forEach { edits.save(it) }
        edits.save(added.copy(dictionaryId = "other"))
        val search = search(originals)
        val first = search.search(id, "", 0, false)
        val second = search.search(id, "", 40, false)
        val last = search.search(id, "", 80, false)
        val rows = first.entries + second.entries + last.entries
        assertTrue(rows.mapNotNull { it.displayedEdit } == listOf(changed, deleted, added))
        val entries = rows.map { it.entry }

        assertEquals(40, first.entries.size)
        assertEquals(40, second.entries.size)
        assertEquals(6, last.entries.size)
        assertTrue(first.hasMore && second.hasMore)
        assertFalse(last.hasMore)
        assertEquals(86, entries.map { it.key }.distinct().size)
        assertEquals(changed, entries.single { it.key == changed.key })
        assertEquals(deleted, entries.single { it.key == deleted.key })
        assertEquals(added, entries.single { it.key == added.key })
    }

    @Test fun changesOnlyCanUndoTombstonesWithoutReadingUnavailableOriginals() {
        val change = DictionaryEdit(id, DictionaryWord("已删词", "yi shan ci", 3), null)
        edits.save(change)
        val search = DictionaryEntrySearch({ _, _ -> error("Original unavailable") }, edits)
        assertTrue(search.search(id, "yishan", 0, true).entries.single().displayedEdit == change)
        edits.undo(change)
        assertTrue(search.search(id, "", 0, true).entries.isEmpty())
    }

    @Test fun locallySavedOriginalRemainsUndoableEvenWhenItsContentIsIdentical() {
        val word = DictionaryWord("公开词", "gong kai ci", 1)
        val search = search(listOf(word))
        val publicRow = search.search(id, "", 0, false).entries.single()
        assertNull(publicRow.displayedEdit)
        edits.save(publicRow.entry)
        val localRow = search.search(id, "", 0, false).entries.single()
        assertTrue(localRow.displayedEdit == publicRow.entry)
        edits.undo(requireNotNull(localRow.displayedEdit))
        assertNull(search.search(id, "", 0, false).entries.single().displayedEdit)
    }

    @Test fun cancellationBeforeSearchDoesNotReadOriginals() {
        val search = search(listOf(DictionaryWord("公开词", "gong kai ci", 1)))
        try {
            Thread.currentThread().interrupt()
            assertThrows(CancellationException::class.java) { search.search(id, "", 0, false) }
            assertEquals(0, originalReads)
        } finally { Thread.interrupted() }
    }

    private fun search(words: List<DictionaryWord>) = DictionaryEntrySearch({ _, consume ->
        originalReads++
        val data = "---\nname: fixture\n...\n" + words.joinToString("\n") { "${it.text}\t${it.reading}\t${it.weight}" }
        data.byteInputStream().use(consume)
    }, edits)

    private class MemoryStore : EncryptedStore {
        private var bytes: ByteArray? = null
        override fun read() = bytes?.copyOf()
        override fun write(plaintext: ByteArray) { bytes = plaintext.copyOf() }
        override fun delete(deleteKey: Boolean) { bytes = null }
    }
}
