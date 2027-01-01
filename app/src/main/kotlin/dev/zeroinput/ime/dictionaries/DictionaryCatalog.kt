package dev.zeroinput.ime.dictionaries

import dev.zeroinput.ime.download.GitHubRoute
import org.jsoup.Jsoup
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

internal enum class DictionarySource(val website: String, val format: String = "rime") {
    WANXIANG("https://github.com/amzxyz/rime-wanxiang"),
    ICE("https://github.com/iDvel/rime-ice"),
    ZHWIKI("https://github.com/felixonmars/fcitx5-pinyin-zhwiki/releases/latest"),
    QQ("https://cdict.qq.pinyin.cn/", "qq"),
    SOGOU("https://pinyin.sogou.com/dict/", "scel");

    val downloadLimit: Long get() = if (format == "rime") 128L * 1024 * 1024 else 32L * 1024 * 1024
}
internal data class CatalogItem(
    val id: String, val title: String, val address: String,
    val category: Boolean = false, val format: String = "rime", val version: String = "",
    val fileIdentity: String? = null,
) {
    val canAccelerate get() = fileIdentity != null && GitHubRoute.eligible(address)
}

/** Converts bounded public catalogs into native rows. HTML scripts are never executed. */
internal class DictionaryCatalog(private val cache: File, private val transport: DictionaryFileDownload) {
    fun list(source: DictionarySource, page: String? = null): List<CatalogItem> = when (source) {
        DictionarySource.QQ, DictionarySource.SOGOU -> website(source, page ?: source.website)
        DictionarySource.ICE -> githubTree("iDvel/rime-ice", "cn_dicts/")
        DictionarySource.WANXIANG -> githubTree("amzxyz/rime-wanxiang", "dicts/")
        DictionarySource.ZHWIKI -> zhwiki()
    }

    fun resolve(source: DictionarySource, item: CatalogItem): String {
        require(!item.category && item.format == source.format)
        return when (source) {
            DictionarySource.QQ -> {
                val detail = DictionaryDownloadTransport.validate(item.address)
                require(detail.host == "cdict.qq.pinyin.cn" && detail.path == "/detail" &&
                    item.id.matches(ID) && queryValue(detail, "dict_id") == item.id)
                "${source.website}download?dict_id=${item.id}"
            }
            DictionarySource.SOGOU -> resolveSogou(item) { read(item.address) }
            else -> validatedAddress(item.address)
        }
    }

    internal fun resolveSogou(item: CatalogItem, html: () -> String): String {
        val detail = DictionaryDownloadTransport.validate(item.address)
        require(detail.host == "pinyin.sogou.com" && item.id.matches(ID) &&
            detail.path.trimEnd('/') == "/dict/detail/index/${item.id}")
        return Jsoup.parse(html(), item.address).select("a[href]").firstNotNullOfOrNull { link ->
            val address = runCatching { secureResolve(item.address, link.attr("href").replace(" ", "%20")) }.getOrNull()
                ?: return@firstNotNullOfOrNull null
            val uri = URI(address)
            address.takeIf {
                uri.host == detail.host && uri.path == "/d/dict/download_cell.php" &&
                    queryValue(uri, "id") == item.id && !queryValue(uri, "name").isNullOrBlank()
            }
        } ?: error("Source has no supported download")
    }

    private fun website(source: DictionarySource, address: String): List<CatalogItem> {
        return parseWebsite(source, address, read(address))
    }

    internal fun parseWebsite(source: DictionarySource, address: String, html: String): List<CatalogItem> {
        val document = Jsoup.parse(html, address)
        val current = DictionaryDownloadTransport.validate(address)
        val navigation = LinkedHashMap<String, CatalogItem>()
        val downloads = LinkedHashMap<String, CatalogItem>()
        for (link in document.select("a[href]")) {
            val href = link.attr("href")
            val title = link.text().trim()
            if (title.isEmpty() || title.length > 160) continue
            val uri = runCatching { URI(secureResolve(address, href)) }.getOrNull() ?: continue
            if (uri.host != current.host) continue
            val category = if (source == DictionarySource.QQ) uri.path == "/list"
                else uri.path.startsWith("/dict/cate/index/")
            val detail = if (source == DictionarySource.QQ) uri.path == "/detail"
                else uri.path.startsWith("/dict/detail/index/")
            if (!category && !detail) continue
            val url = uri.toASCIIString()
            val id = if (source == DictionarySource.QQ) {
                queryValue(uri, if (category) "cate_id" else "dict_id") ?: continue
            } else (if (category) SOGOU_CATEGORY else SOGOU_DETAIL)
                .matchEntire(uri.path)?.groupValues?.get(1) ?: continue
            if (!id.matches(ID)) continue
            val item = CatalogItem(id, title, url, category, source.format)
            if (category) {
                // Category and page links share a route. Preserve the query needed by the source.
                if (uri.path.trimEnd('/') == current.path.trimEnd('/') && uri.rawQuery == current.rawQuery) continue
                navigation.putIfAbsent(url, item)
            } else {
                downloads.putIfAbsent(id, item)
            }
            require(navigation.size + downloads.size <= MAX_ITEMS)
        }
        require(downloads.isNotEmpty() || navigation.isNotEmpty()) { "Source catalog unavailable" }
        return downloads.values + navigation.values
    }

    private fun githubTree(repo: String, prefix: String): List<CatalogItem> {
        val metadata = JSONObject(read("https://api.github.com/repos/$repo"))
        val commit = JSONObject(read("https://api.github.com/repos/$repo/commits/${metadata.getString("default_branch")}"))
            .getString("sha")
        return githubTreeAt(repo, prefix, commit)
    }

    /** The existing receipt has no revision field. Its original URL must encode the installed revision. */
    fun matchesRevision(source: DictionarySource, item: CatalogItem): Boolean {
        if (item.category || item.format != source.format || item.address.length !in 1..2048) return false
        val name = "${item.id}.dict.yaml"
        if (source == DictionarySource.ZHWIKI) {
            // An encoded release filename can be valid for direct access but ineligible for a relay.
            if (!RELEASE_TAG.matches(item.version) || item.id.length !in 1..160 ||
                item.id.any { it == '/' || it == '\\' || it.isISOControl() }) return false
            val path = "/felixonmars/fcitx5-pinyin-zhwiki/releases/download/${item.version}/$name"
            return item.address == URI("https", "github.com", path, null).toASCIIString()
        }
        if (!GitHubRoute.eligible(item.address) || item.address.substringAfterLast('/') != name) return false
        return when (source) {
            DictionarySource.WANXIANG -> COMMIT.matches(item.version) && item.address.startsWith(
                "https://raw.githubusercontent.com/amzxyz/rime-wanxiang/${item.version}/dicts/")
            DictionarySource.ICE -> COMMIT.matches(item.version) && item.address.startsWith(
                "https://raw.githubusercontent.com/iDvel/rime-ice/${item.version}/cn_dicts/")
            else -> false
        }
    }

    /** A direct metadata lookup may yield a valid file with no identity suitable for a relay. */
    fun reviewedFile(source: DictionarySource, item: CatalogItem): CatalogItem {
        require(matchesRevision(source, item))
        return revisionFiles(source, item.version).single { it.id == item.id && it.address == item.address }
    }

    /** Never fall back to the current default branch or latest release during recovery. */
    fun revisionFiles(source: DictionarySource, version: String): List<CatalogItem> =
        when (source) {
            DictionarySource.WANXIANG -> githubTreeAt("amzxyz/rime-wanxiang", "dicts/", version)
            DictionarySource.ICE -> githubTreeAt("iDvel/rime-ice", "cn_dicts/", version)
            DictionarySource.ZHWIKI -> {
                require(RELEASE_TAG.matches(version))
                val files = parseZhwiki(read("https://api.github.com/repos/felixonmars/fcitx5-pinyin-zhwiki/releases/tags/$version"))
                require(files.all { it.version == version })
                files
            }
            else -> error("Unsupported dictionary")
        }

    private fun githubTreeAt(repo: String, prefix: String, commit: String): List<CatalogItem> {
        require(COMMIT.matches(commit))
        val response = JSONObject(read("https://api.github.com/repos/$repo/git/trees/$commit?recursive=1"))
        return parseGithubTree(response, repo, prefix, commit)
    }

    internal fun parseGithubTree(response: JSONObject, repo: String, prefix: String, commit: String): List<CatalogItem> {
        require(COMMIT.matches(commit))
        require(!response.optBoolean("truncated"))
        val entries = response.getJSONArray("tree")
        val output = ArrayList<CatalogItem>()
        val counts = mutableMapOf<String, Int>()
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            val path = entry.getString("path")
            if (!path.startsWith(prefix) || !path.endsWith(".dict.yaml") || entry.getString("type") != "blob") continue
            // An over-limit file can become downloadable in the next revision under the same short name.
            val id = path.substringAfterLast('/').removeSuffix(".dict.yaml")
            counts[id] = (counts[id] ?: 0) + 1
            require(counts.size <= MAX_ITEMS)
            if (entry.optLong("size", -1) > DictionarySource.WANXIANG.downloadLimit) continue
            require(output.size < MAX_ITEMS)
            require(path.matches(Regex("[a-zA-Z0-9_./-]+")) && !path.contains(".."))
            output += CatalogItem(id, path.substringAfterLast('/'),
                validatedAddress("https://raw.githubusercontent.com/$repo/$commit/$path"), version = commit,
                fileIdentity = entry.optString("sha").takeIf { it.matches(COMMIT) })
        }
        return output.filter { counts[it.id] == 1 }
    }

    private fun zhwiki(): List<CatalogItem> {
        return parseZhwiki(read("https://api.github.com/repos/felixonmars/fcitx5-pinyin-zhwiki/releases/latest"))
    }

    internal fun parseZhwiki(json: String): List<CatalogItem> {
        val release = JSONObject(json)
        val assets: JSONArray = release.getJSONArray("assets")
        val output = ArrayList<CatalogItem>()
        for (index in 0 until assets.length()) {
            val asset = assets.getJSONObject(index)
            val name = asset.getString("name")
            if (!name.endsWith(".dict.yaml")) continue
            if (asset.optLong("size", -1) > DictionarySource.ZHWIKI.downloadLimit) continue
            require(output.size < MAX_ITEMS)
            output += CatalogItem(name.removeSuffix(".dict.yaml"), name,
                validatedAddress(asset.getString("browser_download_url")), version = release.getString("tag_name"),
                fileIdentity = asset.optString("digest").takeIf { it.matches(Regex("sha256:[a-f0-9]{64}")) }?.removePrefix("sha256:"))
        }
        return output
    }

    private fun read(address: String): String = PublicDownloadFiles.use(cache) { file ->
        transport.download(address, file, 4 * 1024 * 1024, timeoutMillis = 30_000)
        file.readText(Charsets.UTF_8)
    }

    private fun secureResolve(base: String, href: String): String {
        val resolved = URI(base).resolve(href).toASCIIString()
        return validatedAddress(resolved)
    }

    private fun validatedAddress(address: String): String = DictionaryDownloadTransport.validate(address).toASCIIString()

    private fun queryValue(uri: URI, key: String): String? = uri.rawQuery.orEmpty().split('&')
        .filter { it.startsWith("$key=") }.singleOrNull()?.substringAfter('=')

    private companion object {
        const val MAX_ITEMS = 1024
        val COMMIT = Regex("[a-f0-9]{40}")
        val RELEASE_TAG = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,79}")
        val ID = Regex("[a-zA-Z0-9]{1,40}")
        val SOGOU_CATEGORY = Regex("/dict/cate/index/([0-9]{1,40})(?:/(?:default|updatetime|download)(?:/[0-9]{1,8})?)?/?")
        val SOGOU_DETAIL = Regex("/dict/detail/index/([0-9]{1,40})/?")
    }
}
