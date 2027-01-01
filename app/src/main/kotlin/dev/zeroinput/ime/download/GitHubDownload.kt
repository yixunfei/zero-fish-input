package dev.zeroinput.ime.download

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.radiobutton.MaterialRadioButton
import dev.zeroinput.ime.R

/** Only public, independently verifiable file URLs can use a relay. Never wrap a redirect. */
internal enum class GitHubRoute(val relay: String?) {
    DIRECT(null), GH_PROXY("gh-proxy.com");

    fun address(original: String): String {
        if (this == DIRECT) return original
        require(eligible(original))
        val archive = archiveUrl.matchEntire(original)
        val target = if (archive == null) original
            else "https://github.com/amzxyz/rime-wanxiang/archive/" + archive.groupValues[1] + ".zip"
        return "https://$relay/$target"
    }

    companion object {
        private val archiveUrl = Regex("https://codeload[.]github[.]com/amzxyz/rime-wanxiang/zip/([0-9a-f]{40})")
        private val releases = Regex("https://github[.]com/(yixunfei/zero-fish-input|felixonmars/fcitx5-pinyin-zhwiki)" +
            "/releases/download/[A-Za-z0-9_-][A-Za-z0-9._-]{0,100}/[A-Za-z0-9_-][A-Za-z0-9._-]{0,159}")
        private val raw = Regex("https://raw[.]githubusercontent[.]com/(amzxyz/rime-wanxiang|iDvel/rime-ice)" +
            "/[0-9a-f]{40}/(dicts|cn_dicts)/[A-Za-z0-9_./-]+[.]dict[.]yaml")

        fun eligible(address: String) = address.length <= 2048 && !address.contains("..") &&
            !address.contains("/./") && (archiveUrl.matches(address) || releases.matches(address) || raw.matches(address))
    }
}

/** A fresh choice belongs only to this confirmation, even when continuing a partial download. */
internal class GitHubRoutePicker(context: Context) : LinearLayout(context) {
    var route = GitHubRoute.DIRECT
        private set

    init {
        orientation = VERTICAL
        isSaveFromParentEnabled = false
        addView(TextView(context).apply {
            setText(R.string.github_route_title)
            setTextColor(context.getColor(R.color.zero_primary))
            setTypeface(typeface, Typeface.BOLD)
            textSize = 17f
            ViewCompat.setAccessibilityHeading(this, true)
        })
        val choices = RadioGroup(context)
        for (option in GitHubRoute.entries) {
            val button = MaterialRadioButton(context).apply {
                id = View.generateViewId()
                tag = option
                text = option.relay?.let { context.getString(R.string.github_route_relay, it) }
                    ?: context.getString(R.string.github_route_direct)
                textSize = 16f
                minHeight = dp(48)
                filterTouchesWhenObscured = true
                isSaveEnabled = false
            }
            choices.addView(button, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            if (option == GitHubRoute.DIRECT) choices.check(button.id)
        }
        addView(choices, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        val notice = TextView(context).apply {
            setText(R.string.github_route_notice)
            setPadding(0, 0, 0, dp(8))
            visibility = GONE
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addView(notice)
        choices.setOnCheckedChangeListener { group, id ->
            route = group.findViewById<MaterialRadioButton>(id)?.tag as? GitHubRoute ?: GitHubRoute.DIRECT
            notice.visibility = if (route == GitHubRoute.DIRECT) GONE else VISIBLE
        }
        addView(MaterialDivider(context))
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()

    // Keep dialog actions outside the scrolling content, including for long model licenses.
    fun withMessage(message: CharSequence, option: View? = null) = ScrollView(context).apply {
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(12))
            addView(this@GitHubRoutePicker)
            if (option != null) addView(option, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(TextView(context).apply {
                id = android.R.id.message
                text = message
                textSize = 16f
                setPadding(0, dp(8), 0, 0)
            })
        })
    }
}
