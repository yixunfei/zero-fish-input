package dev.zeroinput.languagepack

import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.EngineDescriptor

/** Keeps enabled, data-only language pack engines in sync with disk. */
class LanguagePackRegistry(
    private val installer: LanguagePackInstaller,
) : AutoCloseable {
    private data class Registration(val factory: LanguagePackEngineFactory, val revision: Long)
    // Never hold this lock across an installer scan or dictionary load.
    private val publication = Any()
    private var closed = false
    private var lastRevision = 0L

    @Volatile
    private var registrations: Map<String, Registration> = emptyMap()
    @Volatile
    private var registeredGeneration = 0L

    /** A list read alone cannot acknowledge an install. The prior engines remain usable until registration. */
    val refreshPending: Boolean get() = registeredGeneration != installer.installGeneration

    private val revocations = installer.observeRevocations { key ->
        // Scans publish under the same installer lock. A failed later scan cannot revive this key.
        synchronized(publication) { registrations = registrations - key }
    }

    /** Return the installed list that produced this exact set of registrations. */
    @Synchronized
    fun refresh(): List<InstalledLanguagePack> = installer.refreshInstalled(::register)

    private fun register(installed: List<InstalledLanguagePack>) {
        val previous = registrations
        var nextRevision = lastRevision
        val refreshed = buildMap {
            installed.filter(InstalledLanguagePack::enabled).forEach { pack ->
                checkPackScanActive()
                recoverable { LanguagePackEngineFactory(pack) }
                    .getOrNull()
                    ?.takeIf { recoverable { it.isAvailable() }.getOrDefault(false) }
                    ?.let { factory ->
                        // Compare verified file hashes on the worker, never on a keystroke.
                        val existing = previous[pack.key]?.takeIf { it.factory.pack.manifest == pack.manifest }
                        put(pack.key, existing ?: Registration(factory, ++nextRevision))
                    }
            }
        }
        checkPackScanActive()
        synchronized(publication) {
            if (closed) return
            lastRevision = nextRevision
            registrations = refreshed
            // The installer lock spans this publication, so a later replacement stays pending.
            registeredGeneration = installer.installGeneration
        }
    }

    /** Registry-local identity of the active contents. Zero means no active pack. */
    fun revision(packKey: String?): Long = if (packKey == null) 0L else registrations[packKey]?.revision ?: 0L

    fun contains(packKey: String?): Boolean = revision(packKey) != 0L

    fun supports(packKey: String, language: InputLanguage): Boolean =
        registrations[packKey]?.factory?.descriptor?.languages?.contains(language) == true

    fun create(packKey: String?): InputEngine? = packKey?.let { key ->
        recoverable { registrations[key]?.factory?.create() }.getOrNull()
    }

    fun descriptors(): List<EngineDescriptor> = registrations.values
        .map { it.factory.descriptor }
        .sortedBy(EngineDescriptor::id)

    fun installed(): List<InstalledLanguagePack> = installer.listInstalled()

    fun available(): List<InstalledLanguagePack> = installer.enabled().filter { contains(it.key) }

    override fun close() = synchronized(publication) {
        revocations.close()
        closed = true
        registrations = emptyMap()
    }
}
