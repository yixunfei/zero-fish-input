package dev.zeroinput.ime.localmodel

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** Worker-only storage. Compose one instance in the app with a root in noBackupFilesDir. */
internal class LocalModelStore(
    private val root: File,
    releases: List<LocalModelRelease>,
    private val availableBytes: (File) -> Long = File::getUsableSpace,
) {
    private val catalog = releases.groupBy(LocalModelRelease::id)
    private val monitor = Any()
    private val recovered = mutableSetOf<String>()
    private val leases = mutableMapOf<File, Int>()
    private val failedChecks = mutableMapOf<String, File>()
    private val interrupted = mutableMapOf<String, Partial>()
    private var installing: Installation? = null

    init {
        require(catalog.values.all { versions -> versions.distinctBy { it.fingerprint }.size == versions.size })
    }

    data class Status(val release: LocalModelRelease?, val failedCheck: Boolean)

    fun status(id: String): Status = synchronized(monitor) {
        recover(id)
        val current = readActive(id)
        if (current == null) return Status(null, Files.exists(activeFile(id).toPath(), NOFOLLOW_LINKS))
        // Restoring the expected length alone cannot clear a previous verification failure.
        if (!current.hasExpectedFiles()) failedChecks[id] = current.directory
        Status(current.release, failedChecks[id] == current.directory)
    }

    fun installed(id: String): LocalModelRelease? = status(id).release

    /** Only a live settings row can reclaim its staging directory. No path leaves the worker. */
    class Retry(val release: LocalModelRelease) {
        @Volatile var revoked = false
            private set
        @Volatile private var saved = 0L
        val bytes: Long get() = if (revoked) 0L else saved
        fun revoke() { revoked = true }
        internal fun record(bytes: Long) { saved = bytes }
    }

    private class Partial(val owner: Retry, val directory: File, val bytes: Long)

    fun discardRevoked() = synchronized(monitor) {
        interrupted.filterValues { it.owner.revoked }.keys.forEach(::discard)
    }

    private fun discard(id: String) {
        interrupted.remove(id)?.let {
            it.owner.record(0)
            deleteTree(it.directory)
        }
    }

    /** open supplies only the reviewed installed files after any archive checks. */
    fun install(
        release: LocalModelRelease,
        open: (LocalModelFile) -> InputStream,
        validate: (List<File>) -> Unit,
        cancelled: () -> Boolean,
        progress: (Long) -> Unit,
    ) = stage(release, null, null, { spec, _ -> open(spec) }, validate, cancelled, progress)

    fun download(
        retry: Retry,
        transfer: LocalModelTransfer,
        open: (LocalModelFile, Long) -> InputStream,
        validate: (List<File>) -> Unit,
        progress: (Long) -> Unit,
    ) = stage(retry.release, retry, transfer, open, validate, transfer::isStopped, progress)

    private fun stage(
        release: LocalModelRelease,
        retry: Retry?,
        transfer: LocalModelTransfer?,
        open: (LocalModelFile, Long) -> InputStream,
        validate: (List<File>) -> Unit,
        cancelled: () -> Boolean,
        progress: (Long) -> Unit,
    ) {
        val id = release.id
        val partial: Partial?
        val installation = synchronized(monitor) {
            require(release in catalog[id].orEmpty())
            check(installing == null) { "A model installation is already active" }
            recover(id)
            active { retry?.revoked == true }
            if (interrupted[id]?.owner !== retry) discard(id)
            partial = interrupted.remove(id)
            retry?.record(0)
            Installation(id).also { installing = it }
        }
        val modelRoot = modelRoot(id)
        val staging = partial?.directory ?: File(modelRoot, "staging-${UUID.randomUUID()}")
        val destination = File(modelRoot, "version-${UUID.randomUUID()}")
        var received = partial?.bytes ?: 0L
        var pause = false
        fun checkActive() { active { installation.removed || retry?.revoked == true || cancelled() } }
        try {
            checkActive()
            Files.createDirectories(modelRoot.toPath())
            if (availableBytes(modelRoot) < release.installedBytes - received) throw ModelSpaceUnavailable()
            if (partial == null) Files.createDirectory(staging.toPath())
            else if (!Files.isDirectory(staging.toPath(), NOFOLLOW_LINKS)) throw DamagedLocalModel()
            var completed = 0L
            val staged = release.files.map { spec ->
                checkActive()
                val file = File(staging, spec.name)
                val prefix = (received - completed).coerceIn(0L, spec.bytes)
                stageFile(file, spec, prefix, open, ::checkActive) { offset ->
                    received = completed + offset
                    progress(received)
                }
                completed += spec.bytes
                file
            }
            checkActive()
            validate(staged)
            synchronized(monitor) {
                checkActive()
                Files.move(staging.toPath(), destination.toPath(), ATOMIC_MOVE)
                publish(modelRoot, destination.name, release.fingerprint, ::checkActive)
                failedChecks.remove(id)
            }
        } catch (error: Exception) {
            pause = error is ModelSourceUnavailable || error is ModelSourceTimeout ||
                (error is CancellationException && transfer?.hasTimedOut() == true)
            throw error
        } finally {
            synchronized(monitor) {
                // Cancelling a live call can surface as a socket failure instead of CancellationException.
                if (pause && transfer?.isCancelled() == false && retry != null && !retry.revoked && !installation.removed &&
                    received in 1 until release.installedBytes) {
                    interrupted[id] = Partial(retry, staging, received)
                    retry.record(received)
                } else deleteTree(staging)
                try { collectInactive(id) } finally { installing = null }
            }
        }
    }

    private fun stageFile(
        file: File,
        spec: LocalModelFile,
        prefix: Long,
        open: (LocalModelFile, Long) -> InputStream,
        checkActive: () -> Unit,
        progress: (Long) -> Unit,
    ) {
        if (prefix > 0 || Files.exists(file.toPath(), NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) || file.length() != prefix) throw DamagedLocalModel()
        }
        if (prefix == spec.bytes) {
            file.inputStream().use { verify(it, spec, checkActive) }
            return
        }
        // Rehash the untrusted prefix before opening a new network stream.
        val digest = MessageDigest.getInstance("SHA-256")
        if (prefix > 0) file.inputStream().use { existing ->
            readBounded(existing, prefix, digest, checkActive) { _, _, _ -> }
        }
        open(spec, prefix).use { source ->
            FileOutputStream(file, prefix > 0).use { output ->
                readBounded(source, spec.bytes - prefix, digest, checkActive) { bytes, count, offset ->
                    output.write(bytes, 0, count)
                    progress(prefix + offset)
                }
                if (digest.digest().modelHex() != spec.sha256) throw DamagedLocalModel()
                output.fd.sync()
            }
        }
    }

    /** The caller must close the native reader before releasing its files. */
    fun acquire(id: String, cancelled: () -> Boolean): Lease? {
        val current = synchronized(monitor) {
            recover(id)
            val selected = readActive(id) ?: return null
            // Reject a missing table or later shard before hashing the first weights file.
            if (!selected.hasExpectedFiles()) {
                active(cancelled)
                failedChecks[id] = selected.directory
                return null
            }
            val directory = selected.directory
            leases[directory] = (leases[directory] ?: 0) + 1
            selected
        }
        val files = current.release.files.map { File(current.directory, it.name) }
        val lease = Lease(current.release, files) { release(id, current.directory) }
        var acquired = false
        try {
            for ((index, spec) in current.release.files.withIndex()) {
                val file = files[index]
                if (!file.matchesSizeAndType(spec)) throw DamagedLocalModel()
                file.inputStream().use { source -> verify(source, spec, { active(cancelled) }) }
            }
            synchronized(monitor) {
                active(cancelled)
                if (readActive(id) != current) return null
                failedChecks.remove(id)
                acquired = true
                return lease
            }
        } catch (_: IOException) {
            synchronized(monitor) {
                active(cancelled)
                if (readActive(id) == current) failedChecks[id] = current.directory
            }
            return null
        } finally {
            if (!acquired) lease.close()
        }
    }

    /** Unpublishes first. A pending installation for this model loses authorization to publish. */
    fun remove(id: String) = synchronized(monitor) {
        recover(id)
        installing?.takeIf { it.id == id }?.removed = true
        discard(id)
        Files.deleteIfExists(activeFile(id).toPath())
        failedChecks.remove(id)
        collect(id, null)
    }

    private fun release(id: String, directory: File) = synchronized(monitor) {
        val remaining = checkNotNull(leases[directory]) - 1
        if (remaining == 0) {
            leases.remove(directory)
            collectInactive(id)
        } else {
            leases[directory] = remaining
        }
    }

    private fun verify(
        source: InputStream,
        spec: LocalModelFile,
        checkActive: () -> Unit,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        readBounded(source, spec.bytes, digest, checkActive) { _, _, _ -> }
        if (digest.digest().modelHex() != spec.sha256) throw DamagedLocalModel()
    }

    private fun readBounded(
        source: InputStream,
        expected: Long,
        digest: MessageDigest,
        checkActive: () -> Unit,
        write: (ByteArray, Int, Long) -> Unit,
    ) {
        val buffer = ByteArray(64 * 1024)
        var bytes = 0L
        while (true) {
            checkActive()
            val wanted = minOf(expected - bytes + 1, buffer.size.toLong()).toInt()
            val count = source.read(buffer, 0, wanted)
            if (count < 0) break
            bytes += count
            if (count == 0 || bytes > expected) throw DamagedLocalModel()
            digest.update(buffer, 0, count)
            write(buffer, count, bytes)
        }
        if (bytes != expected) throw DamagedLocalModel()
    }

    private fun publish(modelRoot: File, version: String, fingerprint: String, checkActive: () -> Unit) {
        val pending = File(modelRoot, "active.pending")
        try {
            FileOutputStream(pending).use { stream ->
                stream.write("$fingerprint\n$version\n".toByteArray(Charsets.US_ASCII))
                stream.fd.sync()
            }
            checkActive()
            Files.move(pending.toPath(), File(modelRoot, "active").toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun recover(id: String) {
        require(id in catalog)
        if (!recovered.add(id)) return
        val directory = modelRoot(id)
        File(directory, "active.pending").delete()
        directory.listFiles().orEmpty().filter { it.name.matches(stagingDirectory) }.forEach(::deleteTree)
        collectInactive(id)
    }

    private fun collectInactive(id: String) {
        val installed = readActive(id)
        if (installed != null || Files.notExists(activeFile(id).toPath(), NOFOLLOW_LINKS)) {
            collect(id, installed?.directory)
        }
    }

    private fun collect(id: String, retained: File?) {
        modelRoot(id).listFiles().orEmpty().forEach { version ->
            if (version.name.matches(versionDirectory) && version != retained && version !in leases) deleteTree(version)
        }
    }

    private fun readActive(id: String): Installed? {
        val pointer = activeFile(id)
        if (!Files.isRegularFile(pointer.toPath(), NOFOLLOW_LINKS) || pointer.length() != POINTER_BYTES.toLong()) return null
        val encoded = ByteArray(POINTER_BYTES)
        try {
            pointer.inputStream().use { source ->
                var offset = 0
                while (offset < encoded.size) {
                    val count = source.read(encoded, offset, encoded.size - offset)
                    if (count <= 0) return null
                    offset += count
                }
                if (source.read() != -1) return null
            }
        } catch (_: IOException) { return null }
        val fields = encoded.toString(Charsets.US_ASCII).split('\n')
        if (fields.size != 3 || !fields[1].matches(versionDirectory) || fields[2].isNotEmpty()) return null
        val release = catalog[id]?.singleOrNull { it.fingerprint == fields[0] } ?: return null
        val directory = File(modelRoot(id), fields[1])
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return null
        return Installed(release, directory)
    }

    private fun Installed.hasExpectedFiles() = release.files.all { File(directory, it.name).matchesSizeAndType(it) }

    private fun File.matchesSizeAndType(spec: LocalModelFile) =
        Files.isRegularFile(toPath(), NOFOLLOW_LINKS) && length() == spec.bytes

    private fun modelRoot(id: String) = File(root, id)
    private fun activeFile(id: String) = File(modelRoot(id), "active")

    private fun deleteTree(file: File) {
        try {
            if (!Files.exists(file.toPath(), NOFOLLOW_LINKS)) return
            Files.walk(file.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
            }
        } catch (_: IOException) {
            // An interrupted cleanup is retried during a later storage mutation or process start.
        } catch (_: java.io.UncheckedIOException) {
            // Directory iteration can fail after the stream opens.
        }
    }

    private class Installation(val id: String) { @Volatile var removed = false }
    private data class Installed(val release: LocalModelRelease, val directory: File)

    internal class Lease(val release: LocalModelRelease, val files: List<File>, private val finish: () -> Unit) : AutoCloseable {
        private val closed = AtomicBoolean()
        override fun close() { if (closed.compareAndSet(false, true)) finish() }
    }

    private companion object {
        const val POINTER_BYTES = 110
        const val UUID_NAME = "[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"
        val versionDirectory = Regex("version-$UUID_NAME")
        val stagingDirectory = Regex("staging-$UUID_NAME")

        fun active(cancelled: () -> Boolean) {
            if (Thread.currentThread().isInterrupted || cancelled()) throw CancellationException()
        }
    }
}

internal class ModelSpaceUnavailable : IOException()
internal class DamagedLocalModel : IOException()
