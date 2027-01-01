package dev.zeroinput.ime.dictionaries

import dev.zeroinput.ime.download.GitHubRoute
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException

class PublicDownloadFilesTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun firstDownloadReclaimsOnlyOwnedFilesAndLeavesOverlappingDownloadsAlone() {
        val cache = directory.root
        val stage = directory.newFolder("public-downloads")
        val leftovers = listOf("catalog-1.tmp", "resource-catalog-12.json", "public-download-123.tmp",
            "public-builtin-1234.zip", "resource-download-12345.zip").map { directory.newFile(it) } +
            directory.newFile(stage.name + "/download-123.tmp")
        val keep = listOf(directory.newFile("catalog-custom.tmp"), directory.newFile("download-123.tmp"),
            directory.newFile(stage.name + "/unrelated.tmp"), directory.newFolder("resource-download-12.zip"))
        fun catalog(write: (File) -> Unit) = DictionaryCatalog(cache, object : DictionaryFileDownload {
            override fun download(address: String, target: File, limit: Long, timeoutMillis: Long, route: GitHubRoute,
                progress: (Long, Long) -> Unit) = write(target)
        })
        val html = """<a href="/detail?dict_id=s332">Words</a>"""
        val first = catalog { active ->
            assertEquals(stage.canonicalFile, active.parentFile)
            assertTrue(leftovers.none { it.exists() })
            active.writeText(html)
            val second = catalog { next ->
                assertNotEquals(active, next)
                assertTrue(active.isFile)
                next.writeText(html)
                throw CancellationException()
            }
            assertThrows(CancellationException::class.java) { second.list(DictionarySource.QQ) }
            assertEquals(html, active.readText())
        }
        assertEquals("s332", first.list(DictionarySource.QQ).single().id)
        assertTrue(keep.all { it.exists() })
        assertEquals(listOf("unrelated.tmp"), stage.list()?.toList())
    }
}
