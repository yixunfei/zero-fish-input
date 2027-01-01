package dev.zeroinput.ime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.settings.refreshAfterLanguagePackImport
import dev.zeroinput.ime.testing.languagePackArchive
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguagePackPublicationTest {
    private val graph get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        as ZeroInputApplication).graph

    private fun install(version: String, value: String) =
        languagePackArchive(version, "Publication fixture", value).inputStream().use(graph.languagePacks::install)

    @Test fun firstKeyboardPreparationAfterAnInterruptedScanRegistersTheReplacement() {
        val version = UUID.randomUUID().toString()
        val first = install(version, "甲")
        try {
            graph.refreshLanguagePacks()
            val revision = graph.languagePackRegistry.revision(first.key)
            assertTrue(revision > 0)
            val replacement = install(version, "乙")
            assertFalse(graph.isLanguagePackDiscoveryComplete())
            Thread.currentThread().interrupt()
            try {
                graph.refreshLanguagePacks()
            } finally {
                Thread.interrupted()
            }
            assertFalse(graph.isLanguagePackDiscoveryComplete())
            assertEquals(revision, graph.languagePackRegistry.revision(first.key))
            assertTrue(graph.installedLanguagePacks().any { it.manifest == first.manifest })
            val request = EngineWarmupRequest(1, InputLanguage.CHINESE, first.key, null,
                SessionPrivacy(isSensitive = false, suggestionsAllowed = true, learningAllowed = false,
                    reason = PrivacyReason.NONE), languagePackRevision = revision)
            checkNotNull(graph.prepareEngine(request)).use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                "nihao".forEach { engine.handle(EngineKey.Character(it.toString())) }
                assertTrue(engine.snapshot.candidates.single().text == "乙")
            }
            assertTrue(graph.isLanguagePackDiscoveryComplete())
            assertTrue(graph.languagePackRegistry.revision(first.key) > revision)
            assertTrue(graph.installedLanguagePacks().any { it.manifest == replacement.manifest })
        } finally {
            graph.languagePacks.removeByKey(first.key)
            graph.refreshLanguagePacks()
        }
    }

    @Test fun leavingThePageAfterPublicationDoesNotCancelTheApplicationScan() {
        val pack = install(UUID.randomUUID().toString(), "甲")
        val resume = CountDownLatch(1)
        try {
            graph.languagePackExecutor.execute { resume.await(10, TimeUnit.SECONDS) }
            try {
                Thread.currentThread().interrupt()
                assertThrows(InterruptedException::class.java) { graph.refreshAfterLanguagePackImport(pack) }
            } finally {
                Thread.interrupted()
                resume.countDown()
            }
            graph.languagePackExecutor.submit {}.get(10, TimeUnit.SECONDS)
            assertTrue(graph.isLanguagePackDiscoveryComplete())
            assertTrue(graph.installedLanguagePacks().any { it.manifest == pack.manifest })
            assertTrue(graph.languagePackRegistry.contains(pack.key))
        } finally {
            resume.countDown()
            graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
        }
    }
}
