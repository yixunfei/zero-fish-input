package dev.zeroinput.ime.localmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelSourceTest {
    @Test fun onlyChatModelsHaveDeviceRamRecommendations() {
        assertEquals(
            mapOf("sensevoice-small-2024" to null, "qwen3-0-6b" to 4, "qwen3-1-7b" to 6,
                "phi-4-mini-instruct" to 8, "qwen3-4b" to 8, NcnnModels.ZH to null, NcnnModels.BILINGUAL to null,
                SpeechModels.TINY to null) + if (dev.zeroinput.ime.BuildConfig.VERIFY_VOX)
                mapOf(SpeechModels.VOX to null) else emptyMap(),
            LocalModelCatalog.entries.associate { it.release.id to it.recommendedRamGb },
        )
    }

    @Test fun speechModelsAreIndependentOfDebugOnlyChatModels() {
        val enabled = LocalModelCatalog.entries.filter { it.openForDownloads }.map { it.release.id }
        val expected = if (dev.zeroinput.ime.BuildConfig.DEBUG) {
            listOf(LocalModelCatalog.DICTATION_ID, "qwen3-0-6b", "qwen3-1-7b", "phi-4-mini-instruct", "qwen3-4b")
        } else listOf(LocalModelCatalog.DICTATION_ID)
        assertEquals(expected + listOf(NcnnModels.ZH, NcnnModels.BILINGUAL, SpeechModels.TINY), enabled)
        assertEquals(null, LocalModelCatalog.speechModel("qwen3-0-6b"))
    }

    @Test fun zipformerDownloadsPinEveryFileAndUseUniqueProjectAssets() {
        val pins = mapOf(
            NcnnModels.ZH to (24_958_874L to "5402797ae12d486a36ab317e314ffc52f4ffb0b4d35d7f8b246c1bf732d38f35"),
            NcnnModels.BILINGUAL to (53_023_752L to "339c900b4fff3a37d5a58b3654f5aa6df595de8955e7886b62ff8e12dc643d3d"),
        )
        for ((id, pin) in pins) {
            val entry = requireNotNull(LocalModelCatalog.speechModel(id))
            val source = requireNotNull(entry.source)
            val release = entry.release
            assertEquals(pin.first, release.downloadBytes)
            assertEquals(pin.second, release.fingerprint)
            assertEquals(7, release.files.size)
            assertEquals(LocalModelLicense.APACHE_2, source.license)
            assertEquals("resources-zipformer-20261231-v1", source.revision)
            assertThrows(IllegalArgumentException::class.java) {
                source.url(LocalModelFile("export.sh", 1, "0".repeat(64)))
            }
            assertThrows(IllegalArgumentException::class.java) {
                LocalModelRelease(id, release.format, pin.first, release.inferenceContractSha256, release.files.reversed())
            }
            for (file in release.files) {
                val first = source.url(file)
                assertEquals("https://github.com/yixunfei/zero-fish-input/releases/download/" +
                    "resources-zipformer-20261231-v1/$id-${file.name}", first.toString())
                val allowed = "https://release-assets.githubusercontent.com/github-production-release-asset/" +
                    "1358954728/11111111-2222-3333-4444-555555555555"
                val target = checkNotNull(first.resolve(allowed))
                assertTrue(source.allowsRedirect(first, target, file, 0))
                assertFalse(source.allowsRedirect(first, target, file, 1))
                assertFalse(source.allowsRedirect(first, checkNotNull(first.resolve("$allowed.other")), file, 0))
                assertFalse(source.allowsRedirect(first, target.newBuilder().host("other.example").build(), file, 0))
                assertFalse(source.allowsRedirect(first, target.newBuilder().scheme("http").build(), file, 0))
                assertFalse(source.allowsRedirect(first, target.newBuilder().port(444).build(), file, 0))
            }
        }
    }

    @Test fun tinyFilesArePinnedDirectOnlyAndCannotRedirectToARelease() {
        val entry = checkNotNull(LocalModelCatalog.speechModel(SpeechModels.TINY))
        val source = checkNotNull(entry.source)
        assertEquals(LocalModelLicense.TINY, source.license)
        assertEquals(39_185_302L, entry.release.downloadBytes)
        assertEquals(listOf("zh.tzf.gz", "silero_vad.onnx.gz"), entry.release.files.map { it.name })
        for (file in entry.release.files) {
            val url = source.url(file)
            assertEquals("https://raw.githubusercontent.com/dkaraush/tinyasr/" +
                "c2e03f26442ab2e4b9e14c3919a85eede2f86d84/models/" + file.name, url.toString())
            assertThrows(IllegalArgumentException::class.java) { source.url(file.copy(bytes = file.bytes + 1)) }
            assertThrows(IllegalArgumentException::class.java) { source.url(file.copy(name = "another.gz")) }
            val asset = checkNotNull(url.resolve("https://release-assets.githubusercontent.com/" +
                "github-production-release-asset/1358954728/aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"))
            assertFalse(source.allowsRedirect(url, asset, file, 0))
        }
    }

    @Test fun readerSelectionPreservesTheOriginalInstallationAndVoxHasNoDownload() {
        val original = checkNotNull(LocalModelCatalog.speechModel(LocalModelCatalog.DICTATION_ID))
        assertTrue(original === LocalModelCatalog.speechModel(SpeechModels.ONNX))
        assertEquals(LocalModelCatalog.DICTATION_ID, original.release.id)
        assertFalse(LocalModelCatalog.entries.any { it.release.id == SpeechModels.ONNX })
        val vox = LocalModelCatalog.speechModel(SpeechModels.VOX)
        assertEquals(dev.zeroinput.ime.BuildConfig.VERIFY_VOX, vox != null)
        if (vox != null) {
            assertFalse(vox.openForDownloads)
            assertEquals(null, vox.source)
            assertEquals(26_004_433L, vox.release.installedBytes)
        }
    }

    @Test fun rejectsUnreviewedTagsAndRedirectsFromOtherFiles() {
        for (tag in listOf("latest", "resources-local-models-20261214-v2", "resources-local-gguf-20261214-v1")) {
            assertThrows(IllegalArgumentException::class.java) { LocalModelSource(tag, LocalModelLicense.APACHE_2) }
        }
        val speech = LocalModelCatalog.entries.first()
        val source = checkNotNull(speech.source)
        val url = source.url(speech.release.files.first())
        val asset = checkNotNull(url.resolve("https://release-assets.githubusercontent.com/" +
            "github-production-release-asset/1358954728/aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"))
        assertFalse(source.allowsRedirect(url, asset, speech.release.files.last(), 0))
    }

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

    @Test fun catalogMatchesReviewedDownloadsAndInstalledProfilesInOrder() {
        // Fingerprints independently computed over the physical files and the frozen inference
        // contracts. They bind names, order, exact lengths and hashes, but not distribution terms.
        val mirror = "https://github.com/yixunfei/zero-fish-input/releases/download/resources-local-gguf-20261210-v1/"
        val small = "https://github.com/yixunfei/zero-fish-input/releases/download/resources-local-models-20261214-v1/"
        val reviewed = listOf(
            Reviewed("sensevoice-small-2024", 239_549_735, LocalModelLicense.FUN_ASR_1_1,
                small,
                "071eb31a4ca917d565f68c8893ea9904f4d7da7a81b08fc61f40f492a2cfee55"),
            Reviewed("qwen3-0-6b", 396_705_472, LocalModelLicense.APACHE_2,
                small,
                "2ac50aa718b5a3bf60f758a7e8c99c1a11352534d2f879c2dfaff7b5c3acbea1"),
            Reviewed("qwen3-1-7b", 1_107_409_472, LocalModelLicense.APACHE_2,
                "https://github.com/yixunfei/zero-fish-input/releases/download/resources-local-gguf-20261213-v1/",
                "bef84725d175086cfa300606caf67eef7c4d421558bf286ab4a5de0133de0e16"),
            Reviewed("phi-4-mini-instruct", 2_491_874_464, LocalModelLicense.MIT, mirror,
                "56f1499dcb63309d13b63e8ebaef90e5c8bf1f13e86a21bb2ee9777111ed493d"),
            Reviewed("qwen3-4b", 2_497_280_448, LocalModelLicense.APACHE_2, mirror,
                "dad977aad0ce9105f0e69264a9e23385558e12d891b9048f5a5561c62449ddba"),
        )
        val entries = LocalModelCatalog.entries.filter {
            it.release.format in setOf(LocalModelFormat.SENSE_VOICE_INT8, LocalModelFormat.GGUF_Q4_K_M)
        }
        assertEquals(reviewed.map { it.id }, entries.map { it.release.id })
        for ((expected, entry) in reviewed.zip(entries)) {
            val source = checkNotNull(entry.source)
            val release = entry.release
            assertEquals(expected.license, source.license)
            assertEquals(expected.bytes, release.downloadBytes)
            assertEquals(expected.bytes, release.files.sumOf { it.bytes })
            assertEquals(expected.fingerprint, release.fingerprint)
            for (file in release.files) {
                assertEquals(expected.directory + file.name, source.url(file).toString())
            }
        }
    }

    private data class Reviewed(val id: String, val bytes: Long, val license: LocalModelLicense,
        val directory: String, val fingerprint: String)

    @Test fun mirroredWeightsRetainTheirUpstreamQuantizationAndProjectDownloadTag() {
        val mirrored = LocalModelCatalog.entries.filter {
            it.release.id !in setOf(SpeechModels.TINY, SpeechModels.VOX)
        }
        assertEquals(listOf(
            LocalModelWeightOrigin("csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
                "2365baeacb507f821a0c8120fcee3d484dba7a07"),
            LocalModelWeightOrigin("unsloth/Qwen3-0.6B-GGUF", "50968a4468ef4233ed78cd7c3de230dd1d61a56b"),
            LocalModelWeightOrigin("unsloth/Qwen3-1.7B-GGUF", "d7f544eead698dbd1f15126ef60b45a1e1933222"),
            LocalModelWeightOrigin("unsloth/Phi-4-mini-instruct-GGUF", "78eb92a46fc37e6b524df991ed9aca9bc6aa7b80"),
            LocalModelWeightOrigin("Qwen/Qwen3-4B-GGUF", "bc640142c66e1fdd12af0bd68f40445458f3869b"),
            LocalModelWeightOrigin("marcoyang/sherpa-ncnn-streaming-zipformer-zh-14M-2023-02-23",
                "caf018c3b4ab7fabb313cbf89066283d38324682"),
            LocalModelWeightOrigin("csukuangfj/sherpa-ncnn-streaming-zipformer-small-bilingual-zh-en-2023-02-16",
                "5fb2fb06fe78a776dbda78226c42d435359064f7"),
        ), mirrored.map { it.upstreamWeights })
        for (entry in mirrored) {
            val source = checkNotNull(entry.source)
            assertEquals("yixunfei/zero-fish-input", source.repository)
            val file = entry.release.files.first()
            val address = source.url(file)
            val otherOrigin = checkNotNull(address.resolve("https://huggingface.co/api/resolve-cache/models/other/file"))
            assertFalse(source.allowsRedirect(address, otherOrigin, file, 0))
        }
    }
}
