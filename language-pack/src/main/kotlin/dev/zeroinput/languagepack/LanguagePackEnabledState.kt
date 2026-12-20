package dev.zeroinput.languagepack

import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Worker-owned enabled flags. Recovery records an explicit disabled flag for every unknown pack. */
internal class LanguagePackEnabledState(
    private val file: File,
    private val installedKeys: () -> Set<String>,
) {
    var invalid = false
        private set
    private var cache: Map<String, Boolean>? = null

    fun read(): MutableMap<String, Boolean> {
        if (!file.isFile) {
            invalid = file.exists() || cache != null || invalid
            return cache?.toMutableMap() ?: mutableMapOf()
        }
        return recoverable {
            val document = file.inputStream().use { LanguagePackManifestReader.read(it, MAX_BYTES) }
            val root = LanguagePackJson.parse(document) as? JSONObject ?: error("Invalid language pack state")
            val state = root.keys().asSequence().associateWith { key ->
                val value = root.get(key)
                require(value is Boolean)
                value
            }
            invalid = false
            cache = state
            state.toMutableMap()
        }.getOrElse {
            invalid = true
            cache?.toMutableMap() ?: mutableMapOf()
        }
    }

    fun readForRemoval(): MutableMap<String, Boolean> {
        val state = read()
        check(!file.exists() || file.isFile) { "Language pack state is not a regular file" }
        if (invalid) write(state)
        return read()
    }

    fun write(state: Map<String, Boolean>) {
        val recovered = state.toMutableMap()
        if (invalid) installedKeys().forEach { recovered.putIfAbsent(it, false) }
        val root = JSONObject().apply { recovered.forEach { (name, value) -> put(name, value) } }
        val bytes = root.toString().toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeBytes(bytes)
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        invalid = false
        cache = recovered
    }

    private companion object { const val MAX_BYTES = 256 * 1024 }
}
