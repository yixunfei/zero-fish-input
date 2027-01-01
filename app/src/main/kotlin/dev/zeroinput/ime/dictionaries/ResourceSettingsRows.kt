package dev.zeroinput.ime.dictionaries

import dev.zeroinput.ime.download.GitHubRoutePicker
import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.ime.R
import dev.zeroinput.languagepack.PublicResourceCatalog
import dev.zeroinput.languagepack.PublicResourcePack
import dev.zeroinput.languagepack.PublicResourceStatus
import dev.zeroinput.languagepack.PublicResourceStore

internal fun PublicResourceStatus.isCurrent(candidate: PublicResourcePack) =
    available && pack.id == candidate.id && pack.version == candidate.version

/** Settings-only resource operations share the page's cancellable, bounded worker. */
internal class ResourceSettingsRows(
    private val context: Context,
    private val store: PublicResourceStore,
    private val transport: DictionaryDownloadTransport,
    private val content: LinearLayout,
    private val command: (String, () -> Unit) -> Unit,
    private val run: (() -> Unit, () -> Unit) -> Unit,
    private val refresh: () -> Unit,
    private val downloadProgress: () -> (Long, Long) -> Unit,
    private val showDialog: (androidx.appcompat.app.AlertDialog) -> Unit,
) {
    fun show(items: List<PublicResourceStatus>, focusId: String?): TextView? {
        var focusRow: TextView? = null
        content.addView(TextView(context).apply { setText(R.string.public_resource_title); setPadding(0, 24, 0, 8) })
        items.forEach { item ->
            val title = title(item.pack.id)
            val state = when {
                item.damaged -> R.string.public_resource_damaged
                item.available && !item.enabled -> R.string.public_resource_disabled
                item.downloaded -> R.string.public_resource_downloaded
                item.bundled -> R.string.public_resource_bundled
                else -> R.string.public_resource_missing
            }
            val heading = TextView(context).apply {
                text = context.getString(R.string.public_resource_item, title, context.getString(state),
                    item.pack.files.sumOf { it.bytes } / 1024 / 1024)
                setPadding(0, 16, 0, 8)
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            }
            if (item.pack.id == focusId) focusRow = heading
            content.addView(heading)
            content.addView(MaterialSwitch(context).apply {
                setText(R.string.public_dictionary_enable)
                isChecked = item.enabled && item.available
                isEnabled = item.available
                setOnCheckedChangeListener { _, enabled -> run({ store.setEnabled(item.pack.id, enabled) }, refresh) }
            })
            command(context.getString(R.string.public_resource_check)) { check(item) }
            if (item.downloaded || item.damaged) command(context.getString(R.string.public_dictionary_remove)) {
                showDialog(MaterialAlertDialogBuilder(context).setMessage(R.string.public_resource_remove_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ -> run({ store.remove(item.pack.id) }, refresh) }.create())
            }
        }
        return focusRow
    }

    private fun check(item: PublicResourceStatus) {
        showDialog(MaterialAlertDialogBuilder(context).setTitle(title(item.pack.id))
            .setMessage(R.string.public_resource_network_notice).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.public_resource_check) { _, _ ->
                var available: PublicResourcePack? = null
                var checked = item
                run({
                    PublicDownloadFiles.use(context.cacheDir) { file ->
                        transport.download(PublicResourceCatalog.ADDRESS, file, PublicResourceCatalog.MAX_BYTES.toLong())
                        available = PublicResourceCatalog.parse(file.readText()).single { it.id == item.pack.id }
                        checked = store.status(item.pack.id)
                    }
                }, { confirmDownload(requireNotNull(available), checked) })
            }.create())
    }

    private fun confirmDownload(pack: PublicResourcePack, previous: PublicResourceStatus) {
        if (previous.isCurrent(pack)) {
            showDialog(MaterialAlertDialogBuilder(context).setMessage(R.string.public_resource_current)
                .setPositiveButton(android.R.string.ok, null).create())
            return
        }
        val builder = MaterialAlertDialogBuilder(context)
        val picker = GitHubRoutePicker(builder.context)
        showDialog(builder.setTitle(title(pack.id))
            .setView(picker.withMessage(context.getString(if (previous.damaged) R.string.public_resource_repair_notice
                else R.string.public_resource_download_notice,
                pack.bytes / 1024 / 1024, pack.license)))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.public_dictionary_download) { _, _ ->
                val progress = downloadProgress()
                val route = picker.route
                run({
                    PublicDownloadFiles.use(context.cacheDir) { file ->
                        transport.download(pack.url, file, pack.bytes, timeoutMillis = 1_800_000, route = route, progress = progress)
                        store.install(pack, file)
                    }
                }, refresh)
            }.create())
    }

    private fun title(id: String): String = context.getString(when (id) {
        "wanxiang-lts" -> R.string.public_resource_lts
        "mini-int8" -> R.string.public_resource_mini
        else -> R.string.public_resource_handwriting
    })
}
