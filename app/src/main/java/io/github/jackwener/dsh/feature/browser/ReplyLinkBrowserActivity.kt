package io.github.jackwener.dsh.feature.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.browser.normalizeBrowserUrl
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.designsystem.PreviewDialog
import io.github.jackwener.dsh.core.platform.AppLanguage
import java.util.UUID
import javax.inject.Inject

internal data class ReplyWebLink(val url: String, val id: String)

@AndroidEntryPoint
class ReplyLinkBrowserActivity : ComponentActivity() {
    @Inject lateinit var browsers: BrowserController
    @Inject lateinit var settings: SettingsRepository
    private var target by mutableStateOf<BrowserTarget?>(null)

    private data class BrowserTarget(val sessionId: String, val link: ReplyWebLink? = null)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accept(intent)
        if (target == null) { finish(); return }
        setContent {
            val preferences by settings.settings.collectAsStateWithLifecycle(null)
            val browser = target ?: return@setContent
            DshTheme(preferences?.theme ?: ThemeMode.System) {
                PreviewDialog(::finish, framed = browser.link != null) {
                    key(browser.sessionId) {
                        BrowserScreen(
                            controller = if (browser.link != null) browsers.replyLinks else browsers,
                            ownerId = browser.sessionId,
                            scope = lifecycleScope,
                            modifier = Modifier.fillMaxSize(),
                            request = browser.link,
                            containerColor = if (browser.link != null) Dsh.colors.bgModule else Dsh.colors.bgLayer2,
                            onClose = if (browser.link != null) ({ finish() }) else null,
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        accept(intent)
        if (target == null) finish()
    }

    private fun accept(intent: Intent) {
        val url = intent.getStringExtra(EXTRA_URL)?.let(::replyLinkUrl)
        val id = intent.getStringExtra(EXTRA_REQUEST)
        val sessionId = intent.getStringExtra(EXTRA_SESSION)?.takeIf(String::isNotBlank)
        target = when {
            url != null && id != null -> BrowserTarget(REPLY_SESSION, ReplyWebLink(url, id))
            sessionId != null -> BrowserTarget(sessionId)
            else -> null
        }
    }

    companion object {
        private const val REPLY_SESSION = "model-reply-link-viewer"
        private const val EXTRA_URL = "reply_link_url"
        private const val EXTRA_REQUEST = "reply_link_request"
        private const val EXTRA_SESSION = "ai_browser_session"

        internal fun intent(context: Context, url: String) = Intent(context, ReplyLinkBrowserActivity::class.java)
            .putExtra(EXTRA_URL, url).putExtra(EXTRA_REQUEST, UUID.randomUUID().toString())

        internal fun sessionIntent(context: Context, sessionId: String) =
            Intent(context, ReplyLinkBrowserActivity::class.java).putExtra(EXTRA_SESSION, sessionId)
    }
}

internal fun replyLinkUrl(raw: String): String? {
    val trimmed = raw.trim()
    val prefix = trimmed.substringBefore("://", missingDelimiterValue = "").lowercase()
    if (prefix != "http" && prefix != "https") return null
    return runCatching { normalizeBrowserUrl(prefix + trimmed.substring(prefix.length)) }.getOrNull()
}
