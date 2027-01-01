package dev.zeroinput.ime.dictionaries

import android.content.ContextWrapper
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import dev.zeroinput.ime.R
import dev.zeroinput.ime.download.GitHubRoute
import dev.zeroinput.ime.download.GitHubRoutePicker
import dev.zeroinput.languagepack.BuiltInDictionaryStore
import dev.zeroinput.languagepack.PublicDictionaryStore
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DictionaryRedownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getNoBackupFilesDir(): File = temp.root
    }
    private val store by lazy { PublicDictionaryStore(context) }
    private val bundled by lazy { BuiltInDictionaryStore(context, store) }
    private val first = "a".repeat(40)
    private val second = "b".repeat(40)
    private val release = CatalogItem("fixture", "fixture.dict.yaml",
        "https://github.com/felixonmars/fcitx5-pinyin-zhwiki/releases/download/v1/fixture.dict.yaml", version = "v1")
    private val requests = mutableListOf<Pair<String, GitHubRoute>>()
    private var metadata: (() -> String) = { error("Unexpected metadata lookup") }
    private val transport = object : DictionaryFileDownload {
        override fun download(address: String, target: File, limit: Long, timeoutMillis: Long,
            route: GitHubRoute, progress: (Long, Long) -> Unit) {
            requests += address to route
            if (address.startsWith("https://api.github.com/")) {
                assertEquals(GitHubRoute.DIRECT, route)
                target.writeText(metadata())
            } else target.writeText(table(address))
        }
    }
    private val catalog by lazy { DictionaryCatalog(context.cacheDir, transport) }
    private val loader by lazy { DictionaryDownloads(context, transport, catalog, store, bundled) }

    private fun table(address: String) = "---\nname: fixture\nversion: '${if (second in address) 2 else 1}'\n...\n汉\than\t10\n"
    private fun ice(version: String) = CatalogItem("fixture", "fixture.dict.yaml",
        "https://raw.githubusercontent.com/iDvel/rime-ice/$version/cn_dicts/fixture.dict.yaml", version = version)

    private fun installAfterReceiptFailure() {
        loader.install(DictionarySource.ICE, ice(first)) { _, _ -> }
        val previous = store.list().single()
        val obstruction = temp.newFile()
        val blocked = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = obstruction
        }
        val secondInstall = DictionaryDownloads(blocked, transport, catalog, store, bundled)
        assertEquals(DictionaryDownloads.InstallResult.SOURCE_NOT_SAVED,
            secondInstall.install(DictionarySource.ICE, ice(second)) { _, _ -> })
        val current = store.list().single()
        assertEquals(previous.sha256, current.sha256)
        assertEquals(second, current.version)
        val saved = JSONObject(temp.root.resolve("dictionary-sources/${current.id}.json").readText())
        assertEquals(ice(first).address, saved.getString("address"))
        requests.clear()
    }

    @Test fun sameNormalizedContentNeverPairsTheNewCommitWithTheOldAddress() {
        installAfterReceiptFailure()
        metadata = { """{"tree":[{"path":"cn_dicts/fixture.dict.yaml","type":"blob"}]}""" }
        loader.redownload(store.list().single()) { _, _ -> }
        assertEquals(listOf(
            "https://api.github.com/repos/iDvel/rime-ice/git/trees/$second?recursive=1" to GitHubRoute.DIRECT,
            ice(second).address to GitHubRoute.DIRECT,
        ), requests)
        assertEquals(second, store.list().single().version)
    }

    @Test fun relayUsesTheNewCommitAndItsRawFileIdentityEvenAfterReceiptFailure() {
        installAfterReceiptFailure()
        val bytes = table(ice(second).address).toByteArray()
        val blob = MessageDigest.getInstance("SHA-1")
        blob.update("blob ${bytes.size}\u0000".toByteArray())
        val id = blob.digest(bytes).joinToString("") { "%02x".format(it) }
        metadata = { """{"tree":[{"path":"cn_dicts/fixture.dict.yaml","type":"blob","sha":"$id"}]}""" }
        loader.redownload(store.list().single(), GitHubRoute.GH_PROXY) { _, _ -> }
        assertEquals(listOf(
            "https://api.github.com/repos/iDvel/rime-ice/git/trees/$second?recursive=1" to GitHubRoute.DIRECT,
            ice(second).address to GitHubRoute.GH_PROXY,
        ), requests)
    }

    @Test fun unavailableNewRevisionNeverFallsBackToAnOldReceiptOrTheDefaultBranch() {
        installAfterReceiptFailure()
        val before = store.list().single()
        metadata = { throw IOException() }
        assertThrows(IOException::class.java) { loader.prepareRedownload(before) }
        assertEquals("https://api.github.com/repos/iDvel/rime-ice/git/trees/$second?recursive=1", requests.single().first)
        assertEquals(before, store.list().single())
    }

    @Test fun unavailableMetadataCanOnlyOfferExplicitDirectAccessForAnExactReceipt() {
        loader.install(DictionarySource.ICE, ice(first)) { _, _ -> }
        val installed = store.list().single()
        requests.clear()
        metadata = { throw IOException() }
        val file = loader.prepareRedownload(installed)
        assertEquals(ice(first).address, file.address)
        assertFalse(file.canAccelerate)
        assertThrows(IllegalArgumentException::class.java) {
            loader.redownload(installed, file, GitHubRoute.GH_PROXY) { _, _ -> }
        }
        assertEquals(1, requests.size)
        loader.redownload(installed, file, GitHubRoute.DIRECT) { _, _ -> }
        assertEquals(ice(first).address to GitHubRoute.DIRECT, requests.last())
    }

    private fun releaseMetadata(digest: String?, version: String = release.version) = JSONObject()
        .put("tag_name", version).put("assets", JSONArray().put(JSONObject()
            .put("name", release.title).put("browser_download_url", release.address).put("digest", digest))).toString()

    @Test fun missingOrInvalidDigestOffersOnlyDirectAndDoesNotDispatchBeforeConfirmation() {
        loader.install(DictionarySource.ZHWIKI, release) { _, _ -> }
        val installed = store.list().single()
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity.get().setTheme(R.style.Theme_ZeroInput)
        activity.setup()
        try {
            val cases = listOf(null to false, "sha256:bad" to false, ("sha256:" + "a".repeat(64)) to true)
            for ((digest, eligible) in cases) {
                requests.clear()
                metadata = { releaseMetadata(digest) }
                val file = loader.prepareRedownload(installed)
                assertEquals("https://api.github.com/repos/felixonmars/fcitx5-pinyin-zhwiki/releases/tags/v1",
                    requests.single().first)
                assertEquals(eligible, file.canAccelerate)
                var selected: GitHubRoute? = null
                val dialog = confirmDictionaryRoute(activity.get(), file) { selected = it }
                dialog.show()
                val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                assertEquals(eligible, hasPicker(checkNotNull(dialog.window).decorView))
                if (!eligible) assertEquals(activity.get().getString(R.string.dictionary_download_direct), button.text.toString())
                assertNull(selected)
                assertTrue(button.performClick())
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(GitHubRoute.DIRECT, selected)
                dialog.dismiss()
            }
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun digestComesFromDirectReleaseCheckAndIsEnforcedOnRelayedBytes() {
        loader.install(DictionarySource.ZHWIKI, release) { _, _ -> }
        val installed = store.list().single()
        val digest = MessageDigest.getInstance("SHA-256").digest(table(release.address).toByteArray())
            .joinToString("") { "%02x".format(it) }
        metadata = { releaseMetadata("sha256:$digest") }
        val verified = loader.prepareRedownload(installed)
        loader.redownload(installed, verified, GitHubRoute.GH_PROXY) { _, _ -> }
        assertEquals(release.address to GitHubRoute.GH_PROXY, requests.last())
        metadata = { releaseMetadata("sha256:" + "a".repeat(64)) }
        val wrong = loader.prepareRedownload(installed)
        assertThrows(IllegalArgumentException::class.java) {
            loader.redownload(installed, wrong, GitHubRoute.GH_PROXY) { _, _ -> }
        }
        assertEquals(installed, store.list().single())
    }

    @Test fun mismatchedReleaseOrRemovedInstallCannotStartAFileDownload() {
        loader.install(DictionarySource.ZHWIKI, release) { _, _ -> }
        val installed = store.list().single()
        requests.clear()
        metadata = { releaseMetadata(null, "v2") }
        assertThrows(IllegalArgumentException::class.java) { loader.prepareRedownload(installed) }
        metadata = { releaseMetadata(null) }
        val verified = loader.prepareRedownload(installed)
        store.remove(installed.id)
        assertThrows(IllegalStateException::class.java) {
            loader.redownload(installed, verified, GitHubRoute.DIRECT) { _, _ -> }
        }
        assertEquals(2, requests.size)
        assertTrue(store.list().isEmpty())
    }

    private fun hasPicker(view: View): Boolean = view is GitHubRoutePicker ||
        view is ViewGroup && (0 until view.childCount).any { hasPicker(view.getChildAt(it)) }
}
