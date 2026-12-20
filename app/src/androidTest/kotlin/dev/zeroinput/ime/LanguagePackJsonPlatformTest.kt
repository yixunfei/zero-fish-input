package dev.zeroinput.ime

import android.content.ContextWrapper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.core.EditorConnection
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionController
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.languagepack.InstalledLanguagePack
import dev.zeroinput.languagepack.LanguagePackEngineFactory
import dev.zeroinput.languagepack.LanguagePackFile
import dev.zeroinput.languagepack.LanguagePackInstaller
import dev.zeroinput.languagepack.LanguagePackRegistry
import dev.zeroinput.languagepack.PublicResourceCatalog
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguagePackJsonPlatformTest {
    @Test fun bundledResourceCatalogChecksExactFormatOnAndroid() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val catalog = assets.open("public-resources/catalog.json").bufferedReader().use { it.readText() }
        val packs = PublicResourceCatalog.parse(catalog)
        assertTrue(packs.any { it.id == PublicResourceCatalog.HANDWRITING_ID })
        val formatField = Regex("""("format"\s*:\s*)1\b""")
        val fractional = formatField.replace(catalog) { it.value + ".00000000000000001" }
        assertTrue(catalog != fractional)
        assertThrows(IllegalArgumentException::class.java) { PublicResourceCatalog.parse(fractional) }
    }

    @Test fun replacingOnlyTheDictionaryInvalidatesTheOldWarmupInTheSameEditor() = withInstaller { installer ->
        val pack = install(installer, manifest())
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        val editor = PackEditor()
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            InputSessionController(editor, graph::createImmediateEngine,
                graph.personalization, deferHeavyEngineCreation = true).use { input ->
                input.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE,
                    PrivacyConfiguration(learningEnabled = false), pack.key)
                val session = InputSession(1, input, SessionConnectionBinding(null), null, null, registry)
                verifyReplacement(installer, registry, session, editor)
            }
        }
    }

    private fun verifyReplacement(installer: LanguagePackInstaller, registry: LanguagePackRegistry,
        session: InputSession, editor: PackEditor) {
        val input = session.controller
        val options = ChineseInputOptions()
        val callbacks = ArrayBlockingQueue<Runnable>(1)
        val worker = BoundedExecutors.singleThread("pack-test", 1)
        try {
            EditorEngineWarmup(worker, prepare = { registry.create(it.languagePackKey) },
                post = callbacks::offer, removePosted = { callbacks.remove(it) },
                matches = { session.matchesWarmup(it, options, false) }, canAdopt = { true },
                beforeAdoption = {}, adopt = input::adoptPreparedEngine, render = {}).use { owner ->
                fun loadPack(): EngineWarmupRequest {
                    assertTrue(owner.needsRequest(input.state, false))
                    val request = session.warmupRequest(options, false)
                    owner.request(request)
                    checkNotNull(callbacks.poll(5, TimeUnit.SECONDS)).run()
                    assertFalse(owner.needsRequest(input.state, true))
                    return request
                }

                val original = loadPack()
                registry.refresh()
                assertTrue(session.matchesWarmup(original, options, false))
                assertFalse(owner.needsRequest(input.state, true))
                "ni".forEach { input.handle(InputCommand.Text(it.toString())) }
                assertTrue(input.state.snapshot.candidates.single().text == "你")

                val updated = "ni\t妮\n".toByteArray()
                val replacement = archive(manifest(updated), updated).inputStream().use(installer::install)
                assertEquals(original.languagePackKey, replacement.key)
                registry.refresh()
                assertFalse(session.matchesWarmup(original, options, false))
                assertFalse(owner.needsRequest(input.state, false))
                assertTrue(owner.retryWhenIdle)
                input.handle(InputCommand.SelectCandidate(0))
                assertTrue(editor.commits == listOf("你"))

                val current = loadPack()
                "ni".forEach { input.handle(InputCommand.Text(it.toString())) }
                assertTrue(input.state.snapshot.candidates.single().text == "妮")
                input.handle(InputCommand.SelectCandidate(0))
                assertTrue(editor.commits == listOf("你", "妮"))
                assertTrue(installer.setEnabled(replacement, false))
                registry.refresh()
                assertFalse(session.matchesWarmup(current, options, false))
                assertTrue(installer.setEnabled(replacement, true))
                registry.refresh()
                assertFalse(session.matchesWarmup(current, options, false))
            }
        } finally {
            worker.shutdownNow()
        }
    }

    private class PackEditor : EditorConnection {
        val commits = mutableListOf<String>()
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String) = commits.add(text)
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
    }

    @Test fun stalledOrInterruptedImportKeepsTheOriginalDictionaryUsable() = withInstaller { installer ->
        val original = install(installer, manifest())
        val data = "ni\t妮\n".toByteArray()
        val bytes = archive(manifest(data), data)
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            val revision = registry.revision(original.key)
            for (interrupt in listOf(false, true)) {
                val source = object : java.io.ByteArrayInputStream(bytes) {
                    var reads = 0
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        check(++reads == 1) { "Read again after import stopped" }
                        if (!interrupt) return 0
                        Thread.currentThread().interrupt()
                        return super.read(buffer, offset, minOf(length, 8))
                    }
                }
                if (interrupt) {
                    try {
                        assertThrows(java.util.concurrent.CancellationException::class.java) { installer.install(source) }
                        assertTrue(Thread.currentThread().isInterrupted)
                    } finally { Thread.interrupted() }
                } else {
                    assertThrows(java.io.IOException::class.java) { installer.install(source) }
                }
                assertEquals(1, source.reads)
                assertTrue(installer.installedSnapshot() == listOf(original))
                registry.refresh()
                assertEquals(revision, registry.revision(original.key))
                checkNotNull(registry.create(original.key)).use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    "ni".forEach { engine.handle(EngineKey.Character(it.toString())) }
                    assertTrue(engine.snapshot.candidates.single().text == "你")
                }
            }
            bytes.inputStream().use(installer::install)
            registry.refresh()
            assertTrue(registry.revision(original.key) > revision)
        }
    }

    @Test fun unreadableInstallRootKeepsTheLastVerifiedRegistryUntilACompleteScan() = withInstaller { installer ->
        assertTrue(installer.refreshInstalled().isEmpty())
        val pack = install(installer, manifest())
        val root = checkNotNull(pack.directory.parentFile?.parentFile)
        val parked = File(root.parentFile, "parked")
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            val revision = registry.revision(pack.key)
            assertTrue(revision > 0)
            check(root.renameTo(parked))
            root.writeText("unavailable")
            try {
                assertThrows(java.io.IOException::class.java) { registry.refresh() }
                assertEquals(listOf(pack), installer.installedSnapshot())
                assertEquals(revision, registry.revision(pack.key))
                checkNotNull(registry.create(pack.key)).use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    "ni".forEach { engine.handle(EngineKey.Character(it.toString())) }
                    assertTrue(engine.snapshot.candidates.single().text == "你")
                }
            } finally {
                check(root.delete() && parked.renameTo(root))
            }
            registry.refresh()
            assertEquals(revision, registry.revision(pack.key))
            File(pack.directory, DICTIONARY_PATH).writeText("invalid")
            registry.refresh()
            assertFalse(registry.contains(pack.key))
            assertTrue(installer.installedSnapshot().isEmpty())
        }
    }

    @Test fun cancelledScanCannotPublishAnEmptyListButTheNextScanRecognizesRemoval() = withInstaller { installer ->
        val pack = install(installer, manifest())
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            val revision = registry.revision(pack.key)
            check(pack.directory.deleteRecursively())
            Thread.currentThread().interrupt()
            try {
                assertThrows(java.util.concurrent.CancellationException::class.java) { registry.refresh() }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
            assertEquals(listOf(pack), installer.installedSnapshot())
            assertEquals(revision, registry.revision(pack.key))
            registry.refresh()
            assertFalse(registry.contains(pack.key))
            assertTrue(installer.installedSnapshot().isEmpty())
        }
    }

    @Test fun queuedToggleCannotDisableAReplacementWithTheSameKey() = withInstaller { installer ->
        val displayed = install(installer, manifest())
        val replacement = install(installer, manifest().replace("Fixture", "Replacement"))
        assertEquals(displayed.key, replacement.key)
        assertFalse(installer.setEnabled(displayed, false))
        assertTrue(installer.listInstalled().single().enabled)
        assertTrue(installer.setEnabled(replacement, false))
        assertFalse(installer.listInstalled().single().enabled)
    }

    @Test fun exactDecimalManifestVersionWorksOnSupportedAndroidVersions() = withInstaller { installer ->
        val pack = install(installer, manifest().replace("\"formatVersion\":1", "\"formatVersion\":1.0"))
        assertEquals(1, pack.manifest.formatVersion)
    }

    @Test fun corruptedEnableStateCannotEnableANewlyInstalledPack() = withInstaller { installer ->
        val original = install(installer, manifest())
        val state = File(requireNotNull(requireNotNull(requireNotNull(original.directory.parentFile).parentFile).parentFile), "enabled.json")
        state.writeText("{ invalid public fixture")
        val added = install(installer, manifest().replace("\"id\":\"fixture\"", "\"id\":\"second\""))
        assertFalse(added.enabled)
        assertTrue(installer.listInstalled().none { it.enabled })
    }

    @Test fun removingWithCorruptStateAfterRestartKeepsOtherPacksDisabled() = withInstaller { installer ->
        val original = install(installer, manifest())
        val other = install(installer, manifest().replace("\"id\":\"fixture\"", "\"id\":\"second\""))
        val root = requireNotNull(original.directory.parentFile?.parentFile?.parentFile)
        File(root, "enabled.json").writeText("{ invalid public fixture")
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val context = object : ContextWrapper(target) {
            override fun getNoBackupFilesDir(): File = requireNotNull(root.parentFile)
        }
        val restarted = LanguagePackInstaller(context)
        assertTrue(restarted.listInstalled().none { it.enabled })

        assertTrue(restarted.remove(original))

        val remaining = restarted.refreshInstalled().single()
        assertEquals(other.key, remaining.key)
        assertFalse(remaining.enabled)
        assertFalse(original.directory.exists())
    }

    @Test fun removalRefusesAnEnableStateDirectoryWithoutRemovingThePack() = withInstaller { installer ->
        val original = install(installer, manifest())
        val root = requireNotNull(original.directory.parentFile?.parentFile?.parentFile)
        val state = File(root, "enabled.json")
        check(!state.exists() || state.delete())
        check(state.mkdir())

        assertFalse(installer.remove(original))

        assertTrue(state.isDirectory)
        assertTrue(original.directory.isDirectory)
        assertEquals(original.key, installer.refreshInstalled().single().key)
    }

    @Test fun symlinkMarkedPayloadIsRejectedBeforeReplacingAnInstalledPack() = withInstaller { installer ->
        val original = install(installer, manifest())
        val bytes = archive(manifest())
        val headers = (0 until bytes.size - 46).filter { offset ->
            bytes[offset] == 0x50.toByte() && bytes[offset + 1] == 0x4b.toByte() &&
                bytes[offset + 2] == 1.toByte() && bytes[offset + 3] == 2.toByte()
        }
        bytes[headers.last() + 5] = 3
        bytes[headers.last() + 41] = 0xa0.toByte()
        assertThrows(IllegalArgumentException::class.java) { bytes.inputStream().use(installer::install) }
        assertEquals(listOf(original), installer.listInstalled())
    }

    @Test fun rapidSerialTogglesUseRequestedValueEvenWithTheOriginalPackSnapshot() = withInstaller { installer ->
        val original = install(installer, manifest())
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val tasks = (0 until 21).map { index -> worker.submit {
                val enabled = index % 2 != 0
                assertTrue(installer.setEnabled(original, enabled))
                assertEquals(enabled, installer.installedSnapshot().single().enabled)
            } }
            tasks.forEach { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            assertFalse(installer.listInstalled().single().enabled)
            assertTrue(original.enabled)
        } finally { worker.shutdownNow() }
    }

    @Test fun androidParserRejectsDepthAndUnquotedTokenBypasses() = withInstaller { installer ->
        val nested = "[".repeat(32) + "0" + "]".repeat(32)
        val invalid = listOf(
            "{\"extra\":$nested}",
            "{x\":$nested,y\":0}",
            manifest() + " {}",
            manifest() + "\u0000{}",
            "/* \" */" + manifest(),
            manifest().replace("\"formatVersion\"", "formatVersion"),
        )
        invalid.forEach { document ->
            assertThrows(IllegalArgumentException::class.java) { install(installer, document) }
            assertTrue(installer.listInstalled().isEmpty())
        }
        val original = install(installer, manifest())
        invalid.forEach { document ->
            assertThrows(IllegalArgumentException::class.java) { install(installer, document) }
            assertEquals(listOf(original), installer.listInstalled())
            assertArrayEquals(DICTIONARY, File(original.directory, DICTIONARY_PATH).readBytes())
        }
    }

    @Test fun androidParserRejectsMalformedAndCoercedManifestWithoutReplacingPack() = withInstaller { installer ->
        val original = install(installer, manifest())
        val invalid = listOf(
            manifest().replace("\"formatVersion\":1", "\"formatVersion\":1.9"),
            manifest().replace("\"formatVersion\":1", "\"formatVersion\":1.00000000000000001"),
            manifest().replace("\"formatVersion\":1", "\"formatVersion\":\"1\""),
            manifest().replace("\"id\":\"fixture\"", "\"id\":true"),
            manifest().replace("\"id\":\"fixture\"", "\"id\":\"other\",\"id\":\"fixture\""),
            manifest().replace("\"files\":", "\"extra\":[1,],\"files\":"),
            manifest().replace("\"files\":", "\"extra\":[1,,2],\"files\":"),
        )
        invalid.forEach { document ->
            assertThrows(IllegalArgumentException::class.java) { install(installer, document) }
            assertEquals(listOf(original), installer.listInstalled())
            assertArrayEquals(DICTIONARY, File(original.directory, DICTIONARY_PATH).readBytes())
        }
    }

    @Test fun androidParserPreservesValidQuotedBracketsAndEscapes() = withInstaller { installer ->
        val original = install(installer, manifest())
        assertEquals("Fixture", original.manifest.displayName)
        assertTrue(LanguagePackEngineFactory(original).isAvailable())
        val escaped = manifest().replace("Fixture", "[ \\\" { \\\" ]")
        val replacement = install(installer, escaped)
        assertEquals("[ \" { \" ]", replacement.manifest.displayName)
        assertEquals(original.key, replacement.key)
        assertEquals(listOf(replacement), installer.listInstalled())
        assertFalse(installer.remove(original))
        assertArrayEquals(DICTIONARY, File(replacement.directory, DICTIONARY_PATH).readBytes())
        assertTrue(LanguagePackEngineFactory(replacement).isAvailable())
    }

    @Test fun streamingDictionaryPreservesRecordPrecedenceAndMappedValuesOnAndroid() = withInstaller { installer ->
        val original = install(installer, manifest())
        val file = File(original.directory, "stream.json").apply {
            writeText("""[{"ni":["你","妮"]},{"extra":"ignored","value":"好","shortcut":"hao"}]""")
        }
        val sha256 = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }
        val pack = original.copy(manifest = original.manifest.copy(
            files = listOf(LanguagePackFile(file.name, sha256, file.length()))))
        val factory = LanguagePackEngineFactory(pack)
        assertTrue(factory.isAvailable())
        val engine = factory.create()
        try {
            engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
            "ni".forEach { engine.handle(EngineKey.Character(it.toString())) }
            assertEquals(listOf("你", "妮"), engine.snapshot.candidates.map { it.text })
            engine.reset()
            "hao".forEach { engine.handle(EngineKey.Character(it.toString())) }
            assertEquals(listOf("好"), engine.snapshot.candidates.map { it.text })
            engine.reset()
            "extra".forEach { engine.handle(EngineKey.Character(it.toString())) }
            assertTrue(engine.snapshot.candidates.isEmpty())
        } finally { engine.close() }
    }

    @Test fun invalidStreamingDictionaryRejectsTheWholePackWithCorrectHashes() = withInstaller { installer ->
        val original = install(installer, manifest())
        val file = File(original.directory, "stream.json")
        for (document in listOf("""{"hao":"好"} {}""", """{"hao":"好","\u0068ao":"坏"}""",
            """{"hao":"\uD800"}""", """{"\uDC00":"好"}""", """{"hao":"\u１２３４"}""", "{\"${"a".repeat(4097)}\":\"好\"}",
            "{\"hao\":\"${"a".repeat(5000)}\\q\"}")) {
            file.writeText(document)
            val sha256 = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            val pack = original.copy(manifest = original.manifest.copy(files = original.manifest.files +
                LanguagePackFile(file.name, sha256, file.length())))
            assertFalse(LanguagePackEngineFactory(pack).isAvailable())
        }
    }

    @Test fun oversizedDictionaryValueIsSkippedAndFollowingValidEntryRemainsUsable() = withInstaller { installer ->
        val original = install(installer, manifest())
        val file = File(original.directory, "stream.json").apply {
            writeText("{\"bad\":\"${"a".repeat(100_000)}\",\"hao\":\"好\"}")
        }
        val sha256 = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }
        val pack = original.copy(manifest = original.manifest.copy(
            files = listOf(LanguagePackFile(file.name, sha256, file.length()))))
        val factory = LanguagePackEngineFactory(pack)
        assertTrue(factory.isAvailable())
        val engine = factory.create()
        try {
            engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
            "hao".forEach { engine.handle(EngineKey.Character(it.toString())) }
            assertEquals(listOf("好"), engine.snapshot.candidates.map { it.text })
        } finally { engine.close() }
    }

    @Test fun failedRemovalCleanupRetiresTheEngineAndKeepsOtherVersionsUsable() = withInstaller { installer ->
        val removed = install(installer, manifest())
        val other = install(installer, manifest().replace("\"version\":\"1\"", "\"version\":\"2\""))
        val parent = checkNotNull(removed.directory.parentFile)
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            val originalRevision = registry.revision(removed.key)
            val otherRevision = registry.revision(other.key)
            assertTrue(originalRevision > 0 && otherRevision > 0)
            // The rename succeeds, but the files inside the moved directory cannot be deleted.
            check(removed.directory.setWritable(false, false))
            try {
                assertTrue(installer.remove(removed))
                assertFalse(removed.directory.exists())
                assertEquals(listOf(other), registry.refresh())
                assertFalse(registry.contains(removed.key))
                assertTrue(registry.create(removed.key) == null)
                assertEquals(otherRevision, registry.revision(other.key))
                assertThrows(IllegalStateException::class.java) { install(installer, manifest()) }
                assertTrue(installer.setEnabled(other, false))
                assertFalse(registry.refresh().single().enabled)
                assertTrue(installer.setEnabled(other, true))
                registry.refresh()
                checkNotNull(registry.create(other.key)).use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    "ni".forEach { engine.handle(EngineKey.Character(it.toString())) }
                    assertEquals("你", engine.snapshot.candidates.single().text)
                }
            } finally {
                parent.listFiles().orEmpty().filter(File::isDirectory).forEach { check(it.setWritable(true, true)) }
            }
            assertEquals(listOf(other), registry.refresh())
            val replacement = install(installer, manifest().replace("Fixture", "Replacement"))
            assertTrue(replacement in registry.refresh())
            assertTrue(registry.revision(replacement.key) > originalRevision)
            assertTrue(installer.remove(replacement))
            assertEquals(listOf(other), registry.refresh())
        }
    }

    @Test fun failedBackupCleanupCannotResurrectAnUninstalledLanguagePack() = withInstaller { installer ->
        val current = withReadOnlyBackup(installer) { active ->
            val removed = installer.remove(active)
            val discovered = installer.refreshInstalled()
            assertFalse("A superseded dictionary returned after removal", removed && discovered.isNotEmpty())
            assertFalse(removed)
            assertEquals(listOf(active), discovered)
            val other = install(installer, manifest().replace("\"version\":\"1\"", "\"version\":\"2\""))
            assertTrue(installer.remove(other))
        }
        assertTrue(installer.remove(current))
        assertTrue(installer.refreshInstalled().isEmpty())
    }

    @Test fun failedBackupCleanupKeepsTheCurrentPackUntilReplacementCanBeRetried() = withInstaller { installer ->
        val next = manifest().replace("Fixture", "Next")
        withReadOnlyBackup(installer) { active ->
            assertThrows(IllegalStateException::class.java) { install(installer, next) }
            assertEquals(listOf(active), installer.installedSnapshot())
            assertEquals(listOf(active), installer.refreshInstalled())
        }
        val replacement = install(installer, next)
        assertEquals("Next", replacement.manifest.displayName)
        assertEquals(listOf(replacement), installer.refreshInstalled())
    }

    private fun withReadOnlyBackup(installer: LanguagePackInstaller,
        test: (InstalledLanguagePack) -> Unit): InstalledLanguagePack {
        val first = install(installer, manifest())
        val parent = checkNotNull(first.directory.parentFile)
        // The parent still permits activation, but deleting the old dictionary files must fail.
        check(first.directory.setWritable(false, false))
        try {
            val data = "ni\t妮\n".toByteArray()
            val active = archive(manifest(data).replace("Fixture", "Current"), data).inputStream().use(installer::install)
            assertEquals("Current", active.manifest.displayName)
            assertTrue(parent.listFiles().orEmpty().any { it.name.startsWith(".1.backup-") })
            assertEquals(listOf(active), installer.refreshInstalled())
            test(active)
            LanguagePackRegistry(installer).use { registry ->
                assertEquals(listOf(active), registry.refresh())
                checkNotNull(registry.create(active.key)).use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    "ni".forEach { engine.handle(EngineKey.Character(it.toString())) }
                    assertTrue(engine.snapshot.candidates.single().text == "妮")
                }
            }
            return active
        } finally {
            parent.listFiles().orEmpty().filter(File::isDirectory).forEach { check(it.setWritable(true, true)) }
        }
    }

    @Test fun signedStagingNamesAreRecoveredWithoutTouchingUnrelatedDirectories() = withInstaller { installer ->
        // The installer fixture uses a dedicated noBackup root; resolve its owned
        // staging directory through the installed package, never app-wide storage.
        val installed = install(installer, manifest())
        val root = checkNotNull(installed.directory.parentFile?.parentFile?.parentFile)
        val staging = File(root, ".staging").apply { mkdirs() }
        val owned = listOf("pack2--1", "pack---9223372036854775808", "${"x".repeat(64)}-0").map {
            File(staging, it).apply { check(mkdir()) }
        }
        val unrelated = File(staging, "unrelated").apply { check(mkdir()) }
        installer.refreshInstalled()
        assertTrue(owned.none(File::exists))
        assertTrue(unrelated.isDirectory)
    }

    private fun withInstaller(block: (LanguagePackInstaller) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val parent = target.cacheDir.canonicalFile
        val fixture = File(parent, "language-pack-json-fixture-${UUID.randomUUID()}").canonicalFile
        check(fixture.parentFile == parent && fixture.mkdir())
        try {
            val storage = File(fixture, "no-backup").apply { check(mkdir()) }
            val cache = File(fixture, "cache").apply { check(mkdir()) }
            val context = object : ContextWrapper(target) {
                override fun getNoBackupFilesDir(): File = storage
                override fun getCacheDir(): File = cache
            }
            block(LanguagePackInstaller(context))
        } finally {
            check(fixture.deleteRecursively())
        }
    }

    @Test fun unusableShortcutsAndBrokenEscapesCannotReplaceAnInstalledPack() = withInstaller { installer ->
        val original = install(installer, manifest())
        for (candidate in listOf("""{"a":"\uD800"}""", """{"shortcut":"a.b","value":"丙"}""")) {
            val bytes = candidate.toByteArray(Charsets.UTF_8)
            val path = "dictionary.json"
            val document = manifest(bytes).replace(DICTIONARY_PATH, path)
            assertThrows(IllegalArgumentException::class.java) {
                archive(document, bytes, path).inputStream().use(installer::install)
            }
            assertEquals(listOf(original), installer.listInstalled())
            assertArrayEquals(DICTIONARY, File(original.directory, DICTIONARY_PATH).readBytes())
        }
        val valid = """{"shortcut":"a-b","value":"\uD840\uDC00"}""".toByteArray()
        val path = "dictionary.json"
        val updated = archive(manifest(valid).replace(DICTIONARY_PATH, path), valid, path)
            .inputStream().use(installer::install)
        assertTrue(LanguagePackEngineFactory(updated).isAvailable())
    }

    @Test fun nonStartingCodesCannotReplaceAUsablePackInAnyDictionaryFormat() = withInstaller { installer ->
        val original = install(installer, manifest())
        for (code in listOf("9", "9b", "-b", "_b", "'b")) {
            for ((path, text) in listOf(
                DICTIONARY_PATH to "$code\t丁\n",
                "dictionary.yaml" to "---\nname: fixture\n...\n丁\t$code\t1\n",
                "dictionary.json" to """{"shortcut":"$code","value":"丁"}""",
            )) {
                val bytes = text.toByteArray()
                val document = manifest(bytes).replace(DICTIONARY_PATH, path)
                assertThrows(IllegalArgumentException::class.java) {
                    archive(document, bytes, path).inputStream().use(installer::install)
                }
                assertEquals(listOf(original), installer.installedSnapshot())
                assertArrayEquals(DICTIONARY, File(original.directory, DICTIONARY_PATH).readBytes())
            }
        }
        LanguagePackRegistry(installer).use { registry ->
            assertEquals(listOf(original), registry.refresh())
            assertTrue(registry.contains(original.key))
        }
    }

    @Test fun malformedPairsAndUnicodeDigitsCannotOverwriteTheRegisteredEngine() = withInstaller { installer ->
        val original = install(installer, manifest())
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            val revision = registry.revision(original.key)
            for (code in listOf("9.b", "+b", "9".repeat(65), "a９b", "a١b")) {
                for ((path, text) in listOf(
                    DICTIONARY_PATH to "$code\tword\n",
                    "dictionary.yaml" to "---\nname: fixture\n...\n$code\tword\n",
                    "dictionary.json" to """[["$code","word"]]""",
                    "dictionary.json" to """{"$code":"word"}""",
                    "dictionary.json" to """{"$code":["word"]}""",
                    "dictionary.json" to """{"shortcut":"$code","value":"word"}""",
                )) {
                    val bytes = text.toByteArray()
                    val document = manifest(bytes).replace(DICTIONARY_PATH, path)
                    assertThrows(IllegalArgumentException::class.java) {
                        archive(document, bytes, path).inputStream().use(installer::install)
                    }
                    assertEquals(listOf(original), installer.installedSnapshot())
                    assertArrayEquals(DICTIONARY, File(original.directory, DICTIONARY_PATH).readBytes())
                }
            }
            assertEquals(listOf(original), registry.refresh())
            assertEquals(revision, registry.revision(original.key))
            checkNotNull(registry.create(original.key)).use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                "word".forEach { engine.handle(EngineKey.Character(it.toString())) }
                assertTrue(engine.snapshot.candidates.isEmpty())
                engine.reset()
                "ni".forEach { engine.handle(EngineKey.Character(it.toString())) }
                assertEquals("你", engine.selectCandidate(0).committedText)
            }
        }
    }

    @Test fun mixedDictionariesKeepHanValuesAndAsciiDigitsAfterReactivation() = withInstaller { installer ->
        for ((path, rows) in listOf(
            DICTIONARY_PATH to "9.b\tword\na９b\t错误\n国\tguo\nA股\tagu\na9b\t第９章\n",
            "dictionary.yaml" to "---\n...\n9.b\tword\na١b\t错误\n国\tguo\nA股\ta gu\t1\na9b\t第９章\n",
            "dictionary.json" to """[["9.b","word"],{"a９b":"错误"},["国","guo"],{"A股":"agu"},{"a9b":"第９章"}]""",
        )) {
            val bytes = rows.toByteArray()
            val document = manifest(bytes).replace(DICTIONARY_PATH, path)
            val pack = archive(document, bytes, path).inputStream().use(installer::install)
            assertTrue(installer.setEnabled(pack, false))
            assertTrue(installer.setEnabled(pack, true))
            LanguagePackEngineFactory(installer.enabled().single()).create().use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                fun candidates(code: String): List<String> {
                    engine.reset()
                    code.forEach { engine.handle(EngineKey.Character(it.toString())) }
                    return engine.snapshot.candidates.map { it.text }
                }
                assertTrue(candidates("word").isEmpty())
                assertEquals(listOf("国"), candidates("guo"))
                assertEquals(listOf("A股"), candidates("agu"))
                assertEquals(listOf("第９章"), candidates("a9b"))
                assertFalse("错误" in candidates("a"))
            }
        }
    }

    @Test fun nonTextJsonFieldsCannotReplaceAUsablePack() = withInstaller { installer ->
        val rows = listOf(
            """[[null,"word"]]""", """[["ab",null]]""", """{"ab":[null]}""",
            """[["word",{"bad":"no"}]]""", """[[["国","9.b"],"word"]]""",
            """{"shortcut":"ab","value":{"bad":"no"}}""", """{"ab":[["bad"]]}""",
            """{"ab":[true,100]}""", """{"shortcut":false,"value":"word"}""",
        )
        verifyRejectedRows(installer, rows.map { "dictionary.json" to it })
    }

    @Test fun missingColumnsCannotTurnFrequencyIntoACandidate() = withInstaller { installer ->
        val rows = listOf("\tguo\t100", " \tguo\t100", "guo\t\t100", "guo\t  \t100", "guo shifted\t")
        verifyRejectedRows(installer, rows.flatMap {
            listOf(DICTIONARY_PATH to "$it\n", "dictionary.yaml" to "---\n...\n$it\n")
        })
    }

    private fun verifyRejectedRows(installer: LanguagePackInstaller, rows: List<Pair<String, String>>) {
        for ((path, text) in rows) {
            assertThrows(IllegalArgumentException::class.java) { installRows(installer, path, text) }
            assertTrue(installer.listInstalled().isEmpty())
        }
        val original = install(installer, manifest())
        for ((path, text) in rows) {
            assertThrows(IllegalArgumentException::class.java) { installRows(installer, path, text) }
            assertEquals(listOf(original), installer.installedSnapshot())
            assertArrayEquals(DICTIONARY, File(original.directory, DICTIONARY_PATH).readBytes())
        }
        assertTrue(installer.setEnabled(original, false))
        assertTrue(installer.setEnabled(original, true))
        LanguagePackRegistry(installer).use { registry ->
            assertEquals(listOf(original), registry.refresh())
            checkNotNull(registry.create(original.key)).use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                "ni".forEach { engine.handle(EngineKey.Character(it.toString())) }
                assertEquals("你", engine.selectCandidate(0).committedText)
            }
        }
    }

    @Test fun mixedRowsKeepQuotedTextNestedRecordsAndAlignedColumnsAfterReactivation() = withInstaller { installer ->
        for ((path, rows) in listOf(
            DICTIONARY_PATH to "\tguo\t100\n国\tguo\t100\n",
            "dictionary.yaml" to "---\n...\n \tguo\t100\nguo\t\t100\n国\tguo\t100\n",
            "dictionary.json" to """[[null,"bad"],["ab",null],["null","word"],{"ab":[null,"null","100"]},
                {"wrapped":[{"shortcut":"guo","value":"国"}]},["guo",{"bad":"no"}]]""",
        )) {
            val pack = installRows(installer, path, rows)
            assertTrue(installer.setEnabled(pack, false))
            assertTrue(installer.setEnabled(pack, true))
            LanguagePackEngineFactory(installer.enabled().single()).create().use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                fun candidates(code: String): List<String> {
                    engine.reset()
                    code.forEach { engine.handle(EngineKey.Character(it.toString())) }
                    return engine.snapshot.candidates.map { it.text }
                }
                assertEquals(listOf("国"), candidates("guo"))
                assertEquals("国", engine.selectCandidate(0).committedText)
                if (path == "dictionary.json") {
                    assertEquals(listOf("word"), candidates("null"))
                    assertEquals(listOf("null", "100"), candidates("ab"))
                    assertTrue(candidates("bad").isEmpty())
                }
            }
        }
    }

    @Test fun duplicateFromTheFirstDictionaryLeavesRoomForTheLastNewWord() = withInstaller { installer ->
        val base = buildString { repeat(49_999) { append("a\tv$it\n") } }.toByteArray()
        for ((path, rows) in listOf(
            "last.json" to """[["a","v0"],["zz","target"]]""",
            "last.json" to """[["zz","target"]]""",
            "last.txt" to "a\tv0\nzz\ttarget\n",
        )) {
            val files = listOf(DICTIONARY_PATH to base, path to rows.toByteArray())
            val pack = archive(manifest(files), files).inputStream().use(installer::install)
            LanguagePackRegistry(installer).use { registry ->
                registry.refresh()
                checkNotNull(registry.create(pack.key)).use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    repeat(2) { engine.handle(EngineKey.Character("z")) }
                    assertEquals(listOf("target"), engine.snapshot.candidates.map { it.text })
                    assertEquals("target", engine.selectCandidate(0).committedText)
                }
            }
        }
    }

    @Test fun reactivatedPackKeepsTheExactWordAndAllEightLongerChoices() = withInstaller { installer ->
        val files = listOf(
            DICTIONARY_PATH to "aa\tstart\na\tshort\n".toByteArray(),
            "more.json" to """{"aa":["more1","more2","more3","more4","more5","more6","more7"]}""".toByteArray(),
        )
        val pack = archive(manifest(files), files).inputStream().use(installer::install)
        assertTrue(installer.setEnabled(pack, false))
        assertTrue(installer.setEnabled(pack, true))
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            checkNotNull(registry.create(pack.key)).use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                val longer = listOf("start") + (1..7).map { "more$it" }
                val a = EngineKey.Character("a")
                assertEquals(listOf("short") + longer.take(7),
                    engine.handle(a).snapshot.candidates.map { it.text })
                assertEquals("short", engine.selectCandidate(0).committedText)
                longer.forEachIndexed { index, text ->
                    engine.handle(a)
                    assertEquals(longer, engine.handle(a).snapshot.candidates.map { it.text })
                    assertEquals(text, engine.selectCandidate(index).committedText)
                }
            }
        }
    }

    private fun installRows(installer: LanguagePackInstaller, path: String, rows: String): InstalledLanguagePack {
        val bytes = rows.toByteArray()
        val document = manifest(bytes).replace(DICTIONARY_PATH, path)
        return archive(document, bytes, path).inputStream().use(installer::install)
    }

    private fun install(installer: LanguagePackInstaller, document: String) =
        archive(document).inputStream().use(installer::install)

    private fun archive(document: String, dictionary: ByteArray = DICTIONARY, path: String = DICTIONARY_PATH) =
        archive(document, listOf(path to dictionary))

    private fun archive(document: String, files: List<Pair<String, ByteArray>>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(document.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((path, dictionary) in files) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(dictionary)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun manifest(dictionary: ByteArray = DICTIONARY) = manifest(listOf(DICTIONARY_PATH to dictionary))

    private fun manifest(files: List<Pair<String, ByteArray>>): String {
        val declarations = files.joinToString(",") { (path, dictionary) ->
            val sha256 = MessageDigest.getInstance("SHA-256").digest(dictionary)
                .joinToString("") { "%02x".format(it) }
            """{"path":"$path","sha256":"$sha256","size":${dictionary.size}}"""
        }
        return """
            {
              "formatVersion":1,"id":"fixture","displayName":"Fixture","languageTag":"zh",
              "version":"1","engineId":"fixture",
              "files":[$declarations]
            }
        """.trimIndent()
    }

    private companion object {
        const val DICTIONARY_PATH = "dictionary.txt"
        val DICTIONARY = "ni\t你\n".toByteArray(Charsets.UTF_8)
    }
}
