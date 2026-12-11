package dev.zeroinput.ime.localmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelSourceTest {
    @Test fun projectReleaseRedirectIsBoundToItsRepositoryAndAssetPath() {
        val entry = LocalModelCatalog.entries.single { it.release.id == "phi-4-mini-instruct" }
        val source = checkNotNull(entry.source)
        val file = entry.release.files.first()
        val first = source.url(file)
        val asset = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
        val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/1358954728/$asset"
        fun resolve(address: String) = checkNotNull(first.resolve(address))
        assertEquals("github.com", first.host)
        assertTrue(source.allowsRedirect(first, resolve(cdn), file, 0))
        assertFalse(source.allowsRedirect(first, resolve(cdn), file, 1))
        assertFalse(source.allowsRedirect(first, resolve(cdn.replace("1358954728", "1358954729")), file, 0))
        assertFalse(source.allowsRedirect(first, resolve(cdn.replace("release-assets.githubusercontent.com", "example.org")), file, 0))
        assertFalse(source.allowsRedirect(first, resolve(cdn.replace("https:", "http:")), file, 0))
        assertFalse(source.allowsRedirect(first, resolve(cdn.replace("https://", "https://user@")), file, 0))
        assertFalse(source.allowsRedirect(first, resolve(cdn.replace(".com/", ".com:8443/")), file, 0))
        assertFalse(source.allowsRedirect(resolve(cdn), resolve(cdn), file, 1))
    }

    @Test fun catalogUsesActualAscendingDownloadTotals() {
        assertEquals(listOf(239_549_735L, 396_705_472L, 1_107_409_472L, 2_491_874_464L, 2_497_280_448L),
            LocalModelCatalog.entries.map { it.release.downloadBytes })
    }

    @Test fun splitWeightsRetainTheirUpstreamQuantizationAndProjectDownloadTag() {
        val mirrored = LocalModelCatalog.entries.filter { it.upstreamWeights != null }
        assertEquals(listOf(
            LocalModelWeightOrigin("unsloth/Phi-4-mini-instruct-GGUF", "78eb92a46fc37e6b524df991ed9aca9bc6aa7b80"),
            LocalModelWeightOrigin("Qwen/Qwen3-4B-GGUF", "bc640142c66e1fdd12af0bd68f40445458f3869b"),
        ), mirrored.map { it.upstreamWeights })
        for (entry in mirrored) {
            val source = checkNotNull(entry.source)
            assertEquals("yixunfei/zero-fish-input", source.repository)
            assertEquals("resources-local-gguf-20261210-v1", source.revision)
        }
    }
}
