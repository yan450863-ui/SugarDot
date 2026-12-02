package io.github.jackwener.dsh.feature.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.designsystem.Radius
import javax.inject.Inject

@AndroidEntryPoint
class BrowserActivity : ComponentActivity() {
    @Inject lateinit var controller: BrowserController
    @Inject lateinit var settings: SettingsRepository
    private var sessionId by mutableStateOf(MANUAL_SESSION)

    override fun attachBaseContext(newBase: Context) =
        super.attachBaseContext(io.github.jackwener.dsh.core.platform.AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sessionId = sessionOf(intent)
        setContent {
            val preferences by settings.settings.collectAsStateWithLifecycle(null)
            DshTheme(preferences?.theme ?: ThemeMode.System) {
                var expanded by rememberSaveable(sessionId) { mutableStateOf(false) }
                BackHandler(enabled = expanded) { expanded = false }
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (expanded) 0f else 0.38f))
                    .statusBarsPadding().navigationBarsPadding().imePadding(), contentAlignment = Alignment.Center) {
                    if (!expanded) Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null,
                        onClickLabel = androidx.compose.ui.res.stringResource(io.github.jackwener.dsh.R.string.browser_close),
                        onClick = ::finish))
                    val panel = if (expanded) Modifier.fillMaxSize() else Modifier.padding(14.dp)
                        .widthIn(max = 560.dp).heightIn(max = 720.dp).fillMaxSize().clip(Radius.panel)
                        .pointerInput(Unit) {
                            // Panel space belongs to the browser, including areas with no controls.
                            awaitPointerEventScope { while (true) awaitPointerEvent() }
                        }
                    BrowserScreen(controller, sessionId, lifecycleScope, ::finish, panel, expanded) { expanded = !expanded }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sessionId = sessionOf(intent)
    }

    private fun sessionOf(intent: Intent): String =
        intent.getStringExtra(EXTRA_SESSION)?.takeIf { it.isNotBlank() } ?: MANUAL_SESSION

    companion object {
        const val EXTRA_SESSION = "session_id"
        const val MANUAL_SESSION = "manual"

        fun intent(context: Context, sessionId: String? = null): Intent =
            Intent(context, BrowserActivity::class.java).apply {
                putExtra(EXTRA_SESSION, sessionId?.takeIf { it.isNotBlank() } ?: MANUAL_SESSION)
            }
    }
}
