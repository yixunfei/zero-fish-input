package dev.zeroinput.ime.dictionaries

import dev.zeroinput.ime.download.GitHubRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val revision = "a".repeat(40)
    private val release = "https://github.com/yixunfei/zero-fish-input/releases/download/reviewed/weights.gguf"
    private val raw = "https://raw.githubusercontent.com/iDvel/rime-ice/$revision/cn_dicts/test.dict.yaml"
    private val archive = "https://codeload.github.com/amzxyz/rime-wanxiang/zip/$revision"

    @Test fun wrapsOnlyReviewedPublicFilesAndNeverMakesRelaysDirectOrigins() {
        assertEquals(listOf(null, "gh-proxy.com"), GitHubRoute.entries.map { it.relay })
        for (route in GitHubRoute.entries.filter { it.relay != null }) {
            for (address in listOf(raw, release)) {
                assertEquals("https://${route.relay}/$address", route.address(address))
                assertEquals(address, GitHubRoute.DIRECT.address(address))
                assertThrows(IllegalArgumentException::class.java) { DictionaryDownloadTransport.validate(route.address(address)) }
            }
            assertEquals("https://${route.relay}/https://github.com/amzxyz/rime-wanxiang/archive/$revision.zip",
                route.address(archive))
            for (address in listOf(
                release.replace("https:", "http:"), release.replace("github.com", "github.com.bad.example"),
                release.replace("github.com", "user@github.com"), release.replace("github.com", "github.com:8443"),
                "$release?token=public", "$release#part", "$release/../other", "$release%2Fother",
                release.replace("yixunfei", "other"), raw.replace(revision, "main"), raw.replace("test", ".."),
                "https://api.github.com/repos/iDvel/rime-ice", "https://huggingface.co/repo",
                "https://pinyin.sogou.com/dict/", route.address(release),
            )) {
                assertFalse(GitHubRoute.eligible(address))
                assertThrows(IllegalArgumentException::class.java) { route.address(address) }
            }
        }
    }

    @Test fun oldReceiptFetchesIdentityForItsExactCommitAndNeverAnUntrustedUrl() {
        val requests = mutableListOf<String>()
        val transport = object : DictionaryFileDownload {
            override fun download(address: String, target: java.io.File, limit: Long, timeoutMillis: Long, route: GitHubRoute,
                progress: (Long, Long) -> Unit) {
                requests += address
                assertEquals(GitHubRoute.DIRECT, route)
                target.writeText("""{"tree":[{"path":"cn_dicts/test.dict.yaml","type":"blob","size":6,"sha":"$revision"}]}""")
            }
        }
        val catalog = DictionaryCatalog(temp.root, transport)
        val item = CatalogItem("test", "test.dict.yaml", raw, version = revision)
        assertEquals(revision, catalog.reviewedFile(DictionarySource.ICE, item).fileIdentity)
        for (invalid in listOf(item.copy(address = "$raw?data"), item.copy(version = "../other"))) {
            assertThrows(IllegalArgumentException::class.java) { catalog.reviewedFile(DictionarySource.ICE, invalid) }
        }
        assertEquals(listOf("https://api.github.com/repos/iDvel/rime-ice/git/trees/$revision?recursive=1"), requests)
    }

    @Test fun rawTablesRequireTheDirectGitBlobIdAndReleaseTablesRequireSha256() {
        val file = temp.newFile()
        file.writeText("hello\n")
        val git = "ce013625030ba8dba906f756967f9e9ca394464a"
        val sha = "5891b5b522d5df086d0ff0b110fbd9d21bb4fc7163af34d08286a2e846f6be03"
        for ((source, id) in listOf(DictionarySource.ICE to git, DictionarySource.WANXIANG to git, DictionarySource.ZHWIKI to sha)) {
            DictionaryDownloads.verifyPublicFile(file, source, id)
            assertThrows(IllegalArgumentException::class.java) { DictionaryDownloads.verifyPublicFile(file, source, "0".repeat(id.length)) }
        }
        file.writeText("hell0\n")
        assertThrows(IllegalArgumentException::class.java) { DictionaryDownloads.verifyPublicFile(file, DictionarySource.ICE, git) }
        assertThrows(IllegalArgumentException::class.java) { DictionaryDownloads.verifyPublicFile(file, DictionarySource.ZHWIKI, sha) }
        assertFalse(CatalogItem("a", "a", raw).canAccelerate)
        assertTrue(CatalogItem("a", "a", raw, fileIdentity = git).canAccelerate)
    }
}
