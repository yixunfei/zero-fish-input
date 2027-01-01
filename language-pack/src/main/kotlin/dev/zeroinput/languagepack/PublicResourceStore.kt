package dev.zeroinput.languagepack

import android.content.Context
import android.util.AtomicFile
import dev.zeroinput.engine.api.PublicResourceFile
import dev.zeroinput.engine.api.PublicResourceLease
import dev.zeroinput.engine.api.PublicResourceSource
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

data class PublicResourceStatus(val pack: PublicResourcePack, val enabled: Boolean,
    val downloaded: Boolean, val bundled: Boolean, val damaged: Boolean = false) {
    // A registered download takes precedence over the APK copy until it is removed or repaired.
    val available: Boolean get() = !damaged && (downloaded || bundled)
}

/** Worker-only disk operations. Immutable content is shared by bundled and downloaded resources. */
class PublicResourceStore(context: Context) : PublicResourceSource {
    private val context = context.applicationContext
    private val root = File(context.noBackupFilesDir, "public-resources")
    private val monitor = Any()
    private val leases = mutableMapOf<String, Int>()
    private val verifier = ResourceFileVerifier(::digest)
    private val counter = AtomicLong()
    private var cleanedStaging = false
    override val revision: Long get() = counter.get()
    var onPublished: () -> Unit = {}

    fun bundledCatalog(): List<PublicResourcePack> = context.assets.open("public-resources/catalog.json")
        .use { PublicResourceCatalog.parse(String(readBounded(it), Charsets.UTF_8)) }

    fun list(): List<PublicResourceStatus> = synchronized(monitor) {
        val state = stateForRead()
        bundledCatalog().map { status(it, state) }
    }

    /** Check only the requested pack so handwriting never scans unrelated model files. */
    fun status(id: String): PublicResourceStatus = synchronized(monitor) {
        status(bundledCatalog().single { it.id == id }, stateForRead())
    }

    private fun status(base: PublicResourcePack, state: JSONObject): PublicResourceStatus {
        val row = state.optJSONObject(base.id)
        val installed = row?.optJSONObject("pack")?.let(PublicResourceCatalog::pack)
        val downloaded = installed != null && try {
            installed.files.all { valid(File(root, it.sha256), it) }
        } catch (_: java.io.IOException) {
            false
        }
        return PublicResourceStatus(installed ?: base, row?.optBoolean("enabled", true) ?: true,
            downloaded, isBundled(base), damaged = installed != null && !downloaded)
    }

    override fun acquire(id: String): PublicResourceLease? = synchronized(monitor) {
        // Lease consumers must be able to retry I/O failures. A malformed registry still disables all packs.
        val registry = readState() ?: return null
        val state = registry.optJSONObject(id)
        if (state?.optBoolean("enabled", true) == false) return null
        val downloaded = state?.optJSONObject("pack")?.let(PublicResourceCatalog::pack)
        val pack = downloaded ?: bundledCatalog().singleOrNull { it.id == id } ?: return null
        if (downloaded == null && !isBundled(pack)) return null
        val files = pack.files.associate { spec ->
            val blob = blob(spec.sha256)
            if (!valid(blob, spec)) {
                check(downloaded == null) { "Resource unavailable" }
                val temporary = stagingFile()
                try {
                    context.assets.open(spec.name).use { copyVerified(it, temporary, spec) }
                    publishBlob(temporary, blob)
                } finally { temporary.delete() }
            }
            spec.name to PublicResourceFile(blob.absolutePath, spec.bytes, spec.sha256)
        }
        files.values.forEach { leases[it.sha256] = (leases[it.sha256] ?: 0) + 1 }
        object : PublicResourceLease {
            override val files = files
            private var closed = false
            override fun close() = synchronized(monitor) {
                if (!closed) {
                    closed = true
                    files.values.forEach { file ->
                        val remaining = (leases[file.sha256] ?: 1) - 1
                        if (remaining == 0) leases.remove(file.sha256) else leases[file.sha256] = remaining
                    }
                }
            }
        }
    }

    fun install(pack: PublicResourcePack, archive: File) = synchronized(monitor) {
        cleanInterruptedStaging()
        PublicResourceCatalog.pack(pack.json())
        require(archive.isFile && archive.length() == pack.bytes &&
            archive.inputStream().use { digest(it) } == pack.sha256)
        val staging = java.nio.file.Files.createTempDirectory(directory().toPath(), "install-").toFile()
        try {
            try { unpack(pack, archive, staging) }
            catch (_: java.util.zip.ZipException) { throw IllegalArgumentException("Invalid resource archive") }
            active()
            pack.files.forEach { publishBlob(File(staging, it.sha256), blob(it.sha256)) }
            val previous = readState()
            // A removed download has no pack. Reinstalling it is a fresh choice unless a bundled copy remains.
            val enabled = previous?.optJSONObject(pack.id)
                ?.takeIf { it.has("pack") || isBundled(pack) }
                ?.getBoolean("enabled") ?: true
            val state = previous ?: disabledRegistry()
            state.put(pack.id, JSONObject().put("enabled", enabled).put("pack", pack.json()))
            active()
            publish(state, collect = previous != null)
        } finally { staging.deleteRecursively() }
    }

    private fun unpack(pack: PublicResourcePack, archive: File, staging: File) {
        val remaining = pack.files.associateBy { it.name }.toMutableMap()
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                active()
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory)
                val spec = requireNotNull(remaining.remove(entry.name)) { "Unexpected resource entry" }
                require(entry.size == -1L || entry.size == spec.bytes)
                copyVerified(zip, File(staging, spec.sha256), spec)
                zip.closeEntry()
            }
        }
        require(remaining.isEmpty()) { "Incomplete resource" }
    }

    fun setEnabled(id: String, enabled: Boolean) = synchronized(monitor) {
        require(bundledCatalog().any { it.id == id })
        val state = readState() ?: if (enabled) disabledRegistry() else error("Resource registry unavailable")
        state.put(id, (state.optJSONObject(id) ?: JSONObject()).put("enabled", enabled))
        publish(state, collect = false)
    }

    /** Explicit removal disables this pack, including any bundled fallback. */
    fun remove(id: String) = synchronized(monitor) {
        require(bundledCatalog().any { it.id == id })
        val state = checkNotNull(readState()) { "Resource registry unavailable" }
        state.put(id, JSONObject().put("enabled", false))
        publish(state, collect = true)
    }

    private fun collectUnused(state: JSONObject) {
        val keep = leases.keys.toMutableSet()
        state.keys().forEach { id ->
            state.getJSONObject(id).optJSONObject("pack")?.let(PublicResourceCatalog::pack)
                ?.files?.forEach { keep += it.sha256 }
        }
        root.listFiles().orEmpty().filter { it.name.matches(Regex("[a-f0-9]{64}")) && it.name !in keep }
            .forEach { file -> verifier.invalidate(file); file.delete() }
    }

    private fun isBundled(pack: PublicResourcePack): Boolean = pack.files.all { spec ->
        context.assets.list(spec.name.substringBeforeLast('/')).orEmpty().contains(spec.name.substringAfterLast('/'))
    }

    private fun directory(): File = root.apply { check(isDirectory || mkdirs()) }
    private fun blob(hash: String): File = File(directory(), hash)
    private fun stagingFile(): File = File.createTempFile("prepare-", ".tmp", directory())

    private fun cleanInterruptedStaging() {
        if (cleanedStaging) return
        root.listFiles().orEmpty().filter {
            it.name.matches(Regex("install-[0-9]+|prepare-[0-9]+\\.tmp"))
        }.forEach { it.deleteRecursively() }
        cleanedStaging = true
    }

    // Transient storage failures disable reads but must never authorize a replacement or collection.
    private fun stateForRead(): JSONObject = try {
        readState() ?: disabledRegistry()
    } catch (_: java.io.IOException) {
        disabledRegistry()
    }

    /** Missing means first use. Malformed data returns null. Storage errors propagate to writers. */
    private fun readState(): JSONObject? {
        cleanInterruptedStaging()
        val file = AtomicFile(File(root, "registry.json"))
        return try {
            val state = file.readRegistry(PublicResourceCatalog.MAX_BYTES) ?: return JSONObject()
            require(state is JSONObject)
            state.keys().forEach { id ->
                require(PublicResourceCatalog.supports(id))
                val row = state.getJSONObject(id)
                require(row.opt("enabled") is Boolean)
                require(row.length() == if (row.has("pack")) 2 else 1)
                if (row.has("pack")) require(PublicResourceCatalog.pack(row.getJSONObject("pack")).id == id)
            }
            state
        }
        catch (_: org.json.JSONException) { null }
        catch (_: IllegalArgumentException) { null }
        catch (_: java.net.URISyntaxException) { null }
    }

    private fun disabledRegistry(): JSONObject = JSONObject().also { state ->
        bundledCatalog().forEach { state.put(it.id, JSONObject().put("enabled", false)) }
    }

    private fun publish(state: JSONObject, collect: Boolean) {
        AtomicFile(File(directory(), "registry.json")).writeRegistry(state.toString())
        val publication = counter.incrementAndGet()
        onPublished()
        // A synchronous listener can install another pack while holding this reentrant monitor.
        if (collect && revision == publication) collectUnused(state)
    }

    private fun publishBlob(source: File, destination: File) {
        val spec = ResourceFileSpec("blob", source.length(), destination.name)
        if (verifier.valid(destination, spec)) {
            check(source.delete())
            return
        }
        check((leases[destination.name] ?: 0) == 0) { "Resource is in use" }
        verifier.invalidate(destination)
        if (destination.exists()) check(destination.delete())
        check(source.renameTo(destination))
    }

    private fun valid(file: File, spec: ResourceFileSpec): Boolean = verifier.valid(file, spec)

    private fun copyVerified(input: InputStream, output: File, spec: ResourceFileSpec) {
        val hash = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        output.outputStream().use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                active()
                val count = input.read(buffer)
                if (count < 0) break
                bytes += count
                require(bytes <= spec.bytes)
                hash.update(buffer, 0, count)
                stream.write(buffer, 0, count)
            }
        }
        require(bytes == spec.bytes && hex(hash.digest()) == spec.sha256) { "Damaged resource" }
    }

    private fun digest(input: InputStream): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        while (true) { active(); val count = input.read(buffer); if (count < 0) break; hash.update(buffer, 0, count) }
        return hex(hash.digest())
    }
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    private fun active() { if (Thread.currentThread().isInterrupted) throw CancellationException() }
    private fun readBounded(input: InputStream): ByteArray {
        val bytes = input.readBytesWithLimit(PublicResourceCatalog.MAX_BYTES)
        return bytes
    }
    private fun InputStream.readBytesWithLimit(limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(output.size() + count <= limit)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
