package dev.zeroinput.ime.expressions

import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.EmojiHistoryRepository
import dev.zeroinput.userdata.PersonalExpression
import dev.zeroinput.userdata.PersonalExpressionSnapshot
import dev.zeroinput.userdata.PersonalExpressions
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ExpressionPanelCacheTest {
    private val history = EmojiHistoryRepository(object : EncryptedStore {
        private var saved: ByteArray? = null
        override fun read() = saved?.copyOf()
        override fun write(plaintext: ByteArray) {
            saved?.fill(0)
            saved = plaintext.copyOf()
            plaintext.fill(0)
        }
        override fun delete(deleteKey: Boolean) {
            saved?.fill(0)
            saved = null
        }
    })
    private var libraryRevision = 1L
    private val library = PersonalExpressionSnapshot(PersonalExpressions(favorites = setOf("😀")), libraryRevision)
    private val cache = ExpressionPanelCache({ libraryRevision }, history::currentRevision)

    @Test fun displayedFavoriteRetainsTheExactOriginalGroupAndExpiresWithTheSnapshot() {
        val original = PersonalExpression("item", "(test)", "Sample", "", "custom_group")
        cache.publish(PersonalExpressionSnapshot(PersonalExpressions(listOf(original)), libraryRevision), 0L, emptyList())
        val entry = cache.personal.custom.single()
        assertTrue(cache.displayed(entry) == original)
        assertTrue(cache.displayed(entry.copy(name = "Other")) == null)
        libraryRevision++
        assertTrue(cache.displayed(entry) == null)
    }

    @Test fun clearBetweenReadAndDeliveryDiscardsOnlyTheStaleHistory() {
        history.record("😀")
        val revision = history.currentRevision()
        val pending = history.recent()
        assertTrue(pending.isNotEmpty())
        history.clear()
        cache.publish(library, revision, pending)
        assertTrue(cache.recent.isEmpty())
        assertTrue(cache.personal.favorites.isNotEmpty())

        history.record("🙂")
        cache.publish(library, history.currentRevision(), history.recent())
        assertTrue(cache.recent == listOf("🙂"))
    }

    @Test fun clearAfterDeliveryRevokesTheCachedRowsBeforeAnotherRead() {
        history.record("😀")
        cache.publish(library, history.currentRevision(), history.recent())
        assertTrue(cache.recent.isNotEmpty())
        history.clear()
        assertTrue(cache.recent.isEmpty())
        assertTrue(cache.personal.favorites.isNotEmpty())
    }

    @Test fun libraryChangesLeaveHistoryAloneAndSessionEndDropsBoth() {
        history.record("😀")
        cache.publish(library, history.currentRevision(), history.recent())
        libraryRevision++
        assertTrue(cache.personal.favorites.isEmpty())
        cache.publish(library, history.currentRevision(), history.recent())
        assertTrue(cache.personal.favorites.isEmpty())
        assertTrue(cache.recent.isNotEmpty())
        cache.publish(library.copy(revision = libraryRevision), history.currentRevision(), history.recent())
        assertTrue(cache.personal.favorites.isNotEmpty())
        cache.clear()
        assertTrue(cache.personal.favorites.isEmpty() && cache.recent.isEmpty())
    }
}
