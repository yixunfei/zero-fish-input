package dev.zeroinput.languagepack

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

internal fun deleteLanguagePackStagingDirectory(
    directory: File,
    deleteRecursively: (File) -> Boolean = File::deleteRecursively,
) {
    if (!directory.exists()) return
    if (!deleteRecursively(directory) || directory.exists()) {
        throw IOException("Unable to clean language pack staging data")
    }
}

class LanguagePackInstaller(
    private val context: Context,
) {
    private val lock = Any()
    private val installedRoot = File(context.noBackupFilesDir, "language-packs/installed")
    private val stagingRoot = File(context.noBackupFilesDir, "language-packs/.staging")
    private val archiveRoot by lazy {
        File(context.cacheDir, "language-pack-import").apply {
            // Clean process leftovers once. Later copies may still be using their own temporary file.
            listFiles().orEmpty().filter { it.name.matches(Regex("pack-[0-9]+\\.zip")) }.forEach { it.delete() }
        }
    }
    private val stateFile = File(context.noBackupFilesDir, "language-packs/enabled.json")
    /** Last verified filesystem scan; null means discovery has not completed. */
    @Volatile
    private var installedCache: List<InstalledLanguagePack>? = null
    /** Advanced under the installer lock only once a new directory is active. */
    @Volatile
    internal var installGeneration = 0L
        private set
    private val enabledState = LanguagePackEnabledState(stateFile, ::installedKeys)
    private val revocations = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

    /** Called under the installer lock. Only discard in-memory registrations here. */
    internal fun observeRevocations(revoke: (String) -> Unit): AutoCloseable {
        revocations += revoke
        return AutoCloseable { revocations -= revoke }
    }

    /** The caller retains ownership of the supplied stream. */
    fun install(input: InputStream): InstalledLanguagePack = installFromDocument({ true }) { copy -> copy(input) }

    /** The picker owner must close its source before returning. No shared lock spans a provider call. */
    fun installFromDocument(current: () -> Boolean, read: ((InputStream) -> Unit) -> Unit): InstalledLanguagePack {
        fun checkActive() {
            checkPackScanActive()
            if (!current()) throw CancellationException()
        }
        checkActive()
        val archive = File.createTempFile("pack-", ".zip", archiveRoot.apply(File::mkdirs))
        return try {
            FileOutputStream(archive).use { destination ->
                var copied = false
                read { source ->
                    check(!copied)
                    copied = true
                    copyArchive(source, destination, ::checkActive)
                }
                check(copied)
            }
            synchronized(lock) {
                checkActive()
                ZipEntryTypePolicy.validate(archive, MAX_ZIP_ENTRIES, ::checkActive)
                validateAndInstall(archive, ::checkActive)
            }
        } finally {
            archive.delete()
        }
    }

    /** Returns verified packages that are present after a process restart. */
    fun listInstalled(): List<InstalledLanguagePack> = refreshInstalled()

    /**
     * Returns the most recent verified scan without touching the filesystem.
     * Before the first background scan this intentionally returns an empty
     * list instead of doing checksum work on a settings/IME UI thread.
     */
    fun installedSnapshot(): List<InstalledLanguagePack> = installedCache.orEmpty()

    /** Performs a fresh integrity scan and replaces the in-memory snapshot. */
    fun refreshInstalled(): List<InstalledLanguagePack> = refreshInstalled {}

    // Keep replacement and removal out until the registry has read the verified files.
    // Cancellation during registration must leave the previous snapshot intact.
    internal fun refreshInstalled(
        register: (List<InstalledLanguagePack>) -> Unit,
    ): List<InstalledLanguagePack> = synchronized(lock) {
        checkPackScanActive()
        recoverInterruptedInstallations()
        val verified = readInstalledPacks()
        checkPackScanActive()
        register(verified)
        installedCache = verified
        verified
    }

    private fun installedParents() = installedRoot.packEntries(allowMissing = true)
        .filter { it.isDirectory && IDENTIFIER.matches(it.name) }

    private fun readInstalledPacks(checkActive: () -> Unit = ::checkPackScanActive): List<InstalledLanguagePack> {
        val enabled = readEnabledState()
        return installedParents()
            .flatMap { idDirectory ->
                idDirectory.packEntries().filter { it.isDirectory && IDENTIFIER.matches(it.name) }.mapNotNull { versionDirectory ->
                    readInstalled(versionDirectory, enabled, checkActive)
                }
            }
            .sortedWith(compareBy({ it.manifest.displayName }, { it.manifest.id }, { it.manifest.version }))
    }

    /** Keys that cannot be installed or removed until a later cleanup succeeds. */
    private fun recoverInterruptedInstallations(): Set<String> = buildSet {
        stagingRoot.listFiles().orEmpty().filter {
            it.name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}--?[0-9]+"))
        }.forEach(::deleteLanguagePackStagingDirectory)
        installedParents().forEach { parent ->
            val pendingCleanup = LanguagePackRemoval.recover(parent, { staged ->
                File(staged, MANIFEST_PATH).inputStream().use {
                    LanguagePackParser.parse(LanguagePackManifestReader.read(it, MAX_MANIFEST_BYTES.toInt())).version
                }
            }) { version -> key(parent.name, version) in removalState() }
            pendingCleanup.forEach { version -> add(key(parent.name, version)) }
            LanguagePackDirectoryReplacement.recover(parent).forEach { version -> add(key(parent.name, version)) }
        }
    }

    fun installed(): List<InstalledLanguagePack> = listInstalled()

    fun enabled(): List<InstalledLanguagePack> = listInstalled().filter(InstalledLanguagePack::enabled)

    fun setEnabled(pack: InstalledLanguagePack, enabled: Boolean): Boolean =
        setEnabled(pack.manifest.id, pack.manifest.version, enabled, expected = pack.manifest)

    fun setEnabled(id: String, version: String, enabled: Boolean): Boolean =
        setEnabled(id, version, enabled, expected = null)

    private fun setEnabled(id: String, version: String, enabled: Boolean, expected: LanguagePackManifest?): Boolean = recoverable {
        synchronized(lock) {
            recoverInterruptedInstallations()
            val directory = directoryFor(id, version)
            val state = readEnabledState()
            val installed = readInstalled(directory, state) ?: return@synchronized false
            if (expected != null && installed.manifest != expected) return@synchronized false
            // A previously installed dictionary may no longer contain a usable code.
            if (enabled && !LanguagePackEngineFactory(installed.copy(enabled = true)).isAvailable()) {
                return@synchronized false
            }
            state[key(id, version)] = enabled
            writeEnabledState(state)
            if (!enabled) revocations.forEach { it(key(id, version)) }
            val saved = readEnabledState()
            installedCache = installedCache?.map { installed ->
                installed.copy(enabled = saved[installed.key] ?: !enabledState.invalid)
            }
            true
        }
    }.getOrDefault(false)

    fun remove(pack: InstalledLanguagePack): Boolean =
        remove(pack.manifest.id, pack.manifest.version, expected = pack.manifest)

    fun removeByKey(packKey: String): Boolean {
        val separator = packKey.lastIndexOf('@')
        if (separator <= 0 || separator == packKey.lastIndex) return false
        return remove(packKey.substring(0, separator), packKey.substring(separator + 1))
    }

    fun remove(id: String, version: String): Boolean = remove(id, version, expected = null)

    private fun remove(id: String, version: String, expected: LanguagePackManifest?): Boolean = recoverable {
        synchronized(lock) {
            val packKey = key(id, version)
            if (packKey in recoverInterruptedInstallations()) return@synchronized false
            val directory = directoryFor(id, version)
            if (!directory.isDirectory) return@synchronized false
            if (expected != null && readInstalled(directory, readEnabledState())?.manifest != expected) return@synchronized false
            val state = removalState()
            // An explicit flag distinguishes an interrupted move from a committed removal at restart.
            if (packKey !in state) {
                state[packKey] = true
                writeEnabledState(state)
            }
            LanguagePackRemoval.remove(directory) {
                state.remove(packKey)
                writeEnabledState(state)
            }
            installedCache = installedCache?.filterNot { it.key == packKey }
            revocations.forEach { it(packKey) }
            true
        }
    }.getOrDefault(false)

    private fun copyArchive(input: InputStream, output: FileOutputStream, checkActive: () -> Unit) {
        var total = 0L
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val count = readImportChunk(input, buffer, checkActive)
            if (count < 0) break
            total += count
            require(total <= MAX_ARCHIVE_BYTES) { "Language pack archive is too large" }
            output.write(buffer, 0, count)
        }
    }

    private fun readImportChunk(source: InputStream, buffer: ByteArray, checkActive: () -> Unit): Int {
        checkActive()
        val count = source.read(buffer)
        checkActive()
        if (count != -1 && count !in 1..buffer.size) throw IOException("Invalid language pack read")
        return count
    }

    private fun validateAndInstall(archive: File, checkActive: () -> Unit): InstalledLanguagePack {
        checkActive()
        val blocked = recoverInterruptedInstallations()
        checkActive()
        var staging: File? = null
        var failure: Throwable? = null
        try {
            val staged = ZipFile(archive).use { zip ->
                val manifestJson = readManifest(zip)
                val manifest = LanguagePackParser.parse(manifestJson)
                check(key(manifest.id, manifest.version) !in blocked) { "Unable to retire the previous language pack" }
                validateArchiveEntries(zip, manifest)
                val directory = createStagingDirectory(manifest).also { staging = it }
                extractVerifiedFiles(zip, manifest, directory, checkActive)
                checkActive()
                File(directory, MANIFEST_PATH).writeText(manifestJson, StandardCharsets.UTF_8)
                InstalledLanguagePack(manifest, directory)
            }
            checkActive()
            val available = LanguagePackEngineFactory(staged, checkActive).isAvailable()
            checkActive()
            require(available) {
                "Language pack does not contain a supported dictionary"
            }
            val installed = staged.copy(directory = destinationFor(staged.manifest),
                enabled = readEnabledState()[staged.key] ?: !enabledState.invalid)
            val current = installedCache ?: readInstalledPacks(checkActive)
            val next = (current.filterNot { it.key == installed.key } + installed)
                .sortedWith(compareBy({ it.manifest.displayName }, { it.manifest.id }, { it.manifest.version }))
            // Finish all reads and prepare the snapshot before the irreversible rename.
            checkActive()
            LanguagePackDirectoryReplacement.replace(staged.directory, installed.directory)
            staging = null
            installGeneration++
            installedCache = next
            return installed
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            try {
                staging?.let(::deleteLanguagePackStagingDirectory)
            } catch (cleanup: Throwable) {
                val original = failure
                if (original == null) throw cleanup
                original.addSuppressed(cleanup)
            }
        }
    }

    private fun readManifest(zip: ZipFile): String {
        require(zip.size() <= MAX_ZIP_ENTRIES) { "Language pack has too many archive entries" }
        val manifestEntry = zip.getEntry(MANIFEST_PATH) ?: error("Language pack manifest is missing")
        require(!manifestEntry.isDirectory && manifestEntry.size in 1..MAX_MANIFEST_BYTES) {
            "Invalid language pack manifest"
        }
        return zip.getInputStream(manifestEntry).use {
            LanguagePackManifestReader.read(it, MAX_MANIFEST_BYTES.toInt())
        }
    }

    private fun validateArchiveEntries(zip: ZipFile, manifest: LanguagePackManifest) {
        val declared = manifest.files.map(LanguagePackFile::path).toSet() + MANIFEST_PATH
        val actual = zip.entries().asSequence()
            .filterNot { it.isDirectory }
            .map { it.name.replace('\\', '/') }
            .toList()
        require(actual.size == actual.distinct().size) { "Language pack archive has duplicate entries" }
        require(actual.toSet() == declared) { "Language pack archive does not match its manifest" }
        require(manifest.files.sumOf(LanguagePackFile::size) <= MAX_EXTRACTED_BYTES) {
            "Language pack expands beyond the allowed size"
        }
    }

    private fun extractVerifiedFiles(zip: ZipFile, manifest: LanguagePackManifest, staging: File, checkActive: () -> Unit) {
        manifest.files.forEach { declared ->
            checkActive()
            val entry = zip.getEntry(declared.path) ?: error("Missing ${declared.path}")
            require(entry.size == declared.size) { "Size mismatch for ${declared.path}" }
            val destination = PackPathPolicy.resolveInside(staging, declared.path)
            destination.parentFile?.mkdirs()
            val digest = MessageDigest.getInstance("SHA-256")
            zip.getInputStream(entry).use { source ->
                FileOutputStream(destination).use { output ->
                    copyWithDigest(BufferedInputStream(source), output, digest, declared.size, checkActive)
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            require(actualHash == declared.sha256) { "Checksum mismatch for ${declared.path}" }
        }
    }

    private fun copyWithDigest(
        source: InputStream,
        output: FileOutputStream,
        digest: MessageDigest,
        expectedSize: Long,
        checkActive: () -> Unit,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var copied = 0L
        while (true) {
            val count = readImportChunk(source, buffer, checkActive)
            if (count < 0) break
            copied += count
            require(copied <= expectedSize) { "Language pack entry exceeds declared size" }
            digest.update(buffer, 0, count)
            output.write(buffer, 0, count)
        }
        require(copied == expectedSize) { "Language pack entry is truncated" }
    }

    private fun createStagingDirectory(manifest: LanguagePackManifest): File {
        val root = stagingRoot.apply(File::mkdirs)
        return File(root, "${manifest.id}-${System.nanoTime()}").apply {
            require(mkdirs()) { "Unable to create language pack staging directory" }
        }
    }

    private fun destinationFor(manifest: LanguagePackManifest): File {
        return directoryFor(manifest.id, manifest.version)
    }

    private fun readInstalled(
        directory: File,
        enabled: Map<String, Boolean>,
        checkActive: () -> Unit = ::checkPackScanActive,
    ): InstalledLanguagePack? = recoverable {
        checkActive()
        val manifestFile = File(directory, MANIFEST_PATH)
        require(manifestFile.isFile) { "Language pack manifest is missing" }
        require(manifestFile.length() in 1..MAX_MANIFEST_BYTES) { "Invalid language pack manifest" }
        val manifest = manifestFile.inputStream().use {
            LanguagePackParser.parse(LanguagePackManifestReader.read(it, MAX_MANIFEST_BYTES.toInt()))
        }
        require(directory.name == manifest.version && directory.parentFile?.name == manifest.id) {
            "Language pack directory does not match its manifest"
        }
        manifest.files.forEach { declared ->
            val payload = PackPathPolicy.resolveInside(directory, declared.path)
            require(payload.isFile && payload.length() == declared.size) {
                "Language pack payload is missing or truncated"
            }
            require(digestMatches(payload, declared, checkActive)) {
                "Language pack payload checksum mismatch"
            }
        }
        InstalledLanguagePack(manifest, directory, enabled[key(manifest.id, manifest.version)] ?: !enabledState.invalid)
    }.getOrNull()

    private fun digestMatches(file: File, declared: LanguagePackFile, checkActive: () -> Unit): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var copied = 0L
        file.inputStream().buffered().use { source ->
            while (true) {
                val count = readImportChunk(source, buffer, checkActive)
                if (count < 0) break
                copied += count
                if (copied > declared.size) return false
                digest.update(buffer, 0, count)
            }
        }
        if (copied != declared.size) return false
        val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
        return actualHash == declared.sha256
    }

    private fun directoryFor(id: String, version: String): File {
        require(IDENTIFIER.matches(id)) { "Invalid language pack id" }
        require(IDENTIFIER.matches(version)) { "Invalid language pack version" }
        val root = installedRoot.canonicalFile
        val directory = File(root, "$id/$version").canonicalFile
        require(directory.path.startsWith(root.path + File.separator)) {
            "Language pack path escapes its destination"
        }
        return directory
    }

    private fun readEnabledState(): MutableMap<String, Boolean> = enabledState.read()

    private fun removalState(): MutableMap<String, Boolean> = enabledState.readForRemoval()

    private fun writeEnabledState(state: Map<String, Boolean>) = enabledState.write(state)

    private fun installedKeys(): Set<String> = installedParents()
        .flatMap { id -> id.packEntries().filter { it.isDirectory && IDENTIFIER.matches(it.name) }
            .map { version -> key(id.name, version.name) } }
        .toSet()

    private fun key(id: String, version: String): String = "$id@$version"

    private companion object {
        const val MANIFEST_PATH = "manifest.json"
        const val BUFFER_SIZE = 16 * 1024
        const val MAX_ZIP_ENTRIES = 2_049
        const val MAX_MANIFEST_BYTES = 256L * 1024
        const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024
        const val MAX_EXTRACTED_BYTES = 256L * 1024 * 1024
        val IDENTIFIER = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    }
}
