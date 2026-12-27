package dev.zeroinput.userdata

import android.content.Context
import dev.zeroinput.ai.api.AiConversation
import dev.zeroinput.ai.api.AiConversationRevision
import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ai.api.AiLimits
import dev.zeroinput.ai.api.AiMessage
import dev.zeroinput.ai.api.AiRole
import dev.zeroinput.security.EncryptedFileStore
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.security.SecurityAliases
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class AiConversationRepository(private val store: EncryptedStore) {
    constructor(context: Context) : this(
        EncryptedFileStore(context, "ai-conversations.bin", SecurityAliases.AI_CONVERSATIONS),
    )

    companion object {
        fun localModels(context: Context) = AiConversationRepository(
            EncryptedFileStore(context, "ai-local-conversations.bin", SecurityAliases.AI_LOCAL_CONVERSATIONS),
        )

        private const val MAX_STORE_BYTES = 4 * 1024 * 1024
    }

    private val lock = Any()
    // Bounded by the saved record count. No message or title is cached here.
    private val revisions = mutableMapOf<String, AiConversationRevision>()
    private var deletionFailed = false
    private val deletionObservers = CopyOnWriteArrayList<(String) -> Unit>()

    /** Observers only revoke in-memory selections and post to their owner thread. */
    fun observeDeletion(observer: (String) -> Unit): AutoCloseable {
        deletionObservers += observer
        return AutoCloseable { deletionObservers.remove(observer) }
    }

    fun list(): List<AiConversation> = synchronized(lock) {
        check(!deletionFailed) { "AI data unavailable" }
        load()
    }

    fun listSummaries(current: () -> Boolean = { true }): List<AiConversationSummary> = synchronized(lock) {
        checkCurrent(current)
        list().map { AiConversationSummary(it.id, it.title, it.updatedAtEpochMillis,
            revisions.getOrPut(it.id) { AiConversationRevision() }) }
            .also { checkCurrent(current) }
    }

    private fun matches(target: AiConversationSummary, value: AiConversation): Boolean =
        value.id == target.id && target.revision === revisions[value.id] &&
            value.title == target.title && value.updatedAtEpochMillis == target.updatedAtEpochMillis

    fun find(id: String, current: () -> Boolean = { true }): AiConversation? = synchronized(lock) {
        checkCurrent(current)
        list().firstOrNull { it.id == id }.also { checkCurrent(current) }
    }

    /** A null base creates a new record. Continuations require the exact previously saved snapshot. */
    fun upsert(
        conversation: AiConversation,
        expected: AiConversation? = null,
        current: () -> Boolean = { true },
    ): Boolean = synchronized(lock) {
        checkCurrent(current)
        val stored = list()
        checkCurrent(current)
        if (stored.firstOrNull { it.id == conversation.id } != expected) return false
        val values = stored.filterNot { it.id == conversation.id }.plus(conversation)
            .sortedByDescending { it.updatedAtEpochMillis }
        check(values.size <= AiLimits.MAX_CONVERSATIONS) { "AI conversation storage is full" }
        checkCurrent(current)
        persist(values, current)
        revisions.remove(conversation.id)
        true
    }

    fun clear() = synchronized(lock) {
        deletionFailed = true
        revisions.clear()
        store.delete(deleteKey = true)
        deletionFailed = false
    }

    fun rename(target: AiConversationSummary, title: String, expected: AiConversation? = null,
        current: () -> Boolean = { true }): AiConversation? = synchronized(lock) {
        checkCurrent(current)
        val normalized = title.trim()
        require(normalized.isNotEmpty() && normalized.length <= AiLimits.MAX_TITLE_CHARS &&
            normalized.none(Char::isISOControl)) { "Invalid AI conversation title" }
        val values = list()
        val original = values.firstOrNull { matches(target, it) } ?: return null
        if (expected != null && expected != original) return null
        val renamed = original.copy(title = normalized)
        checkCurrent(current)
        persist(values.map { if (it.id == target.id) renamed else it }, current)
        revisions.remove(target.id)
        renamed
    }

    fun delete(target: AiConversationSummary, current: () -> Boolean = { true }): Boolean = synchronized(lock) {
        checkCurrent(current)
        val values = list()
        if (values.none { matches(target, it) }) return false
        checkCurrent(current)
        persist(values.filterNot { it.id == target.id }, current)
        revisions.remove(target.id)
        deletionObservers.forEach { it(target.id) }
        true
    }

    private fun checkCurrent(current: () -> Boolean) {
        check(current() && !deletionFailed) { "AI operation expired" }
    }

    private fun load(): List<AiConversation> {
        val bytes = store.read() ?: return emptyList()
        return try {
            require(bytes.size <= MAX_STORE_BYTES)
            withJsonReader(bytes) { reader ->
                var format: Long? = null
                var conversations: List<AiConversation>? = null
                val fields = HashSet<String>()
                reader.beginObject()
                while (reader.hasNext()) {
                    val field = reader.nextName()
                    require(fields.add(field))
                    when (field) {
                        "format" -> format = nextLong(reader)
                        "conversations" -> conversations = readConversations(reader)
                        else -> invalid()
                    }
                }
                reader.endObject()
                require(reader.peek() == android.util.JsonToken.END_DOCUMENT)
                require(format == 1L && conversations != null)
                require(conversations.map { it.id }.toSet().size == conversations.size)
                conversations
            }
        } catch (_: Exception) {
            throw IllegalStateException("AI conversations are invalid")
        } finally { bytes.fill(0) }
    }

    private fun invalid(): Nothing = throw IllegalArgumentException("invalid")

    private fun nextString(reader: android.util.JsonReader): String {
        require(reader.peek() == android.util.JsonToken.STRING)
        return reader.nextString()
    }

    private fun nextLong(reader: android.util.JsonReader): Long {
        require(reader.peek() == android.util.JsonToken.NUMBER)
        return reader.nextString().toLongOrNull() ?: invalid()
    }

    private fun readConversations(reader: android.util.JsonReader): List<AiConversation> {
        val conversations = ArrayList<AiConversation>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(conversations.size < AiLimits.MAX_CONVERSATIONS)
            var id: String? = null
            var title: String? = null
            var messages: List<AiMessage>? = null
            var updatedAt = 0L
            val fields = HashSet<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(fields.add(field))
                when (field) {
                    "id" -> id = nextString(reader)
                    "title" -> title = nextString(reader)
                    "messages" -> messages = readMessages(reader)
                    "updatedAt" -> updatedAt = nextLong(reader)
                    else -> invalid()
                }
            }
            reader.endObject()
            conversations += AiConversation(
                id = id ?: invalid(),
                title = title ?: invalid(),
                messages = messages ?: invalid(),
                updatedAtEpochMillis = updatedAt,
            )
        }
        reader.endArray()
        return conversations
    }

    private fun readMessages(reader: android.util.JsonReader): List<AiMessage> {
        val messages = ArrayList<AiMessage>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(messages.size < AiLimits.MAX_HISTORY_MESSAGES)
            var role: String? = null
            var content: String? = null
            val fields = HashSet<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(fields.add(field))
                when (field) {
                    "role" -> role = nextString(reader)
                    "content" -> content = nextString(reader)
                    else -> invalid()
                }
            }
            reader.endObject()
            messages += AiMessage(AiRole.valueOf(role ?: invalid()), content ?: invalid())
        }
        reader.endArray()
        return messages
    }

    private fun persist(values: List<AiConversation>, current: () -> Boolean) {
        require(values.size <= AiLimits.MAX_CONVERSATIONS)
        values.forEach { conversation ->
            require(conversation.messages.size <= AiLimits.MAX_HISTORY_MESSAGES)
        }
        val root = JSONObject().apply {
            put("format", 1)
            put("conversations", JSONArray().apply {
                values.forEach { conversation ->
                    put(JSONObject().apply {
                        put("id", conversation.id)
                        put("title", conversation.title)
                        put("updatedAt", conversation.updatedAtEpochMillis)
                        put("messages", JSONArray().apply {
                            conversation.messages.forEach { message ->
                                put(JSONObject().apply {
                                    put("role", message.role.name)
                                    put("content", message.content)
                                })
                            }
                        })
                    })
                }
            })
        }
        val bytes = root.toString().toByteArray(StandardCharsets.UTF_8)
        try {
            require(bytes.size <= MAX_STORE_BYTES) { "AI conversation storage is full" }
            checkCurrent(current)
            store.writeGuarded(bytes) { checkCurrent(current) }
        } finally { bytes.fill(0) }
    }
}
