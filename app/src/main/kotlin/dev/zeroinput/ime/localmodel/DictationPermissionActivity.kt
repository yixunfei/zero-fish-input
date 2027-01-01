package dev.zeroinput.ime.localmodel

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.launchSystemPage

/** A permission response can only close this screen. The keyboard requires a new hold. */
class DictationPermissionActivity : AppCompatActivity() {
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        show(if (granted) R.string.local_dictation_hold_again else R.string.local_dictation_permission_denied)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = (application as ZeroInputApplication).graph
        val id = graph.settings.dictationModelId
        if (!graph.settings.localDictationEnabled || !graph.localModels.isSpeechInstalled(id)) {
            finish()
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            show(R.string.local_dictation_hold_again)
        } else if (savedInstanceState == null) {
            launchSystemPage(onFailure = { finish() }) { permission.launch(Manifest.permission.RECORD_AUDIO) }
        }
    }

    private fun show(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
