package io.github.jackwener.dsh.feature.settings

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.KeychainStore
import io.github.jackwener.dsh.core.designsystem.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Suppress SugarDot screen tools even while the platform authentication UI is open. */
internal object KeychainWindow {
    private val windows = AtomicInteger()
    // The Android screen bridge and AccessibilityService run in the UI process.
    // Never perform disk I/O on every accessibility event or persist a stale lock.
    val active: Boolean get() = windows.get() > 0
    fun enter() { windows.incrementAndGet() }
    fun leave() { windows.decrementAndGet() }
}

@dagger.hilt.android.AndroidEntryPoint
class KeychainActivity : ComponentActivity() {
    @javax.inject.Inject lateinit var repository: io.github.jackwener.dsh.core.feedback.RepositoryAccess
    private val githubOnly get() = intent.getBooleanExtra("selectGithub", false)
    private val store by lazy { KeychainStore(applicationContext) }
    private var index by mutableStateOf<KeychainStore.Index?>(null)
    private var busy by mutableStateOf(false)
    private var message by mutableIntStateOf(0)
    private var pending: CancellationSignal? = null
    private var expiry: Job? = null
    private var epoch by mutableLongStateOf(0L)
    private var until = 0L
    private var visible = false
    private var shielding = false
    private var refreshing = false
    private var authenticatedAt: Long? = null
    private var requestedUnlock = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        window.decorView.apply {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            filterTouchesWhenObscured = true
        }
        enableEdgeToEdge()
        setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                DshTheme { SettingsTheme { Surface(Modifier.fillMaxSize()) { key(epoch) { VaultPage() } } } }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        if (!shielding) {
            shielding = true
            KeychainWindow.enter()
        }
    }
    override fun onResume() {
        super.onResume()
        if (authenticatedAt != null) startSession()
        else if (githubOnly && !requestedUnlock) {
            requestedUnlock = true
            unlock()
        }
    }
    override fun onPause() {
        // A device credential dialog can pause us before authentication succeeds.
        if (index != null || refreshing || authenticatedAt != null) lock()
        super.onPause()
    }
    override fun onStop() {
        visible = false
        if (pending == null) lock()
        super.onStop()
    }
    private fun releaseShield() {
        if (shielding) { KeychainWindow.leave(); shielding = false }
    }
    override fun onDestroy() { lock(); releaseShield(); super.onDestroy() }

    private fun lock(reason: Int = 0) {
        epoch++
        expiry?.cancel(); expiry = null
        val signal = pending
        pending = null
        signal?.cancel()
        if (!visible) releaseShield()
        until = 0; index = null; busy = false; refreshing = false; authenticatedAt = null; message = reason
    }

    @Suppress("DEPRECATION")
    private fun unlock() {
        if (!visible || pending != null || busy) return
        if (getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true) {
            message = R.string.kc_screen_lock
            return
        }
        val signal = CancellationSignal()
        expiry = lifecycleScope.launch { delay(120_000L); if (pending === signal) lock(R.string.kc_locked) }
        pending = signal
        busy = true; message = 0
        try {
            val builder = BiometricPrompt.Builder(this).setTitle(getString(R.string.kc_title))
            if (Build.VERSION.SDK_INT >= 30) builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            else builder.setDeviceCredentialAllowed(true)
            builder.build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (pending === signal) lock(R.string.kc_locked)
                }
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (pending !== signal) return
                    pending = null
                    expiry?.cancel()
                    if (isFinishing || isDestroyed) { lock(); return }
                    // Wait for credential confirmation to return the Activity to the foreground.
                    authenticatedAt = SystemClock.elapsedRealtime()
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) startSession()
                    else expiry = lifecycleScope.launch {
                        delay(5_000L)
                        if (authenticatedAt != null) lock(R.string.kc_locked)
                    }
                }
            })
        } catch (_: Exception) { lock(R.string.kc_locked) }
    }

    private fun startSession() {
        val verified = authenticatedAt ?: return
        authenticatedAt = null
        val now = SystemClock.elapsedRealtime()
        if (!visible || now - verified !in 0L..5_000L || getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) {
            lock(R.string.kc_locked)
            return
        }
        expiry?.cancel()
        until = verified + 90_000L
        expiry = lifecycleScope.launch { delay(until - now); lock(R.string.kc_locked) }
        busy = false
        perform({ store.list() }) { index = it }
    }

    private fun <T> perform(work: () -> T, done: (T) -> Unit) {
        if (busy || !visible) return
        if (SystemClock.elapsedRealtime() >= until) { lock(R.string.kc_locked); return }
        val token = epoch
        busy = true; refreshing = true; message = 0
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { work() }
                if (epoch != token) return@launch
                if (visible && SystemClock.elapsedRealtime() < until) done(result) else lock()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (epoch == token) lock(R.string.kc_error) }
            finally { if (epoch == token) { busy = false; refreshing = false } }
        }
    }

    @Composable private fun VaultPage() {
        val data = index
        var approving by remember { mutableStateOf<KeychainStore.Item?>(null) }
        var editing by remember { mutableStateOf(false) }
        var selected by remember { mutableStateOf<KeychainStore.Item?>(null) }
        var query by remember { mutableStateOf("") }
        val exit: () -> Unit = {
            if (approving != null && !busy) approving = null
            else if (editing && !busy) { editing = false; selected = null }
            else { lock(); finish() }
        }
        BackHandler(onBack = exit)
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            DTopBar(stringResource(if (!editing) R.string.kc_title else if (selected == null) R.string.kc_add else R.string.kc_edit), exit) {
                if (data != null) DButton(stringResource(R.string.kc_lock), { lock() }, variant = BtnVariant.Ghost)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (message != 0) Text(stringResource(message), color = Dsh.colors.error)
                when {
                    data == null -> {
                        Text(stringResource(R.string.kc_notice), style = DshType.s14, color = Dsh.colors.labelSecondary)
                        DButton(stringResource(R.string.kc_unlock), ::unlock, Modifier.fillMaxWidth(), enabled = !busy)
                    }
                    approving != null -> {
                        val item = checkNotNull(approving)
                        Text(stringResource(R.string.conn_grant, item.label, item.account), style = DshType.s14)
                        DButton(stringResource(R.string.conn_use), {
                            perform({ repository.checkTemporary(store.reveal(data.revision, item.id)) }) { activate ->
                                activate()
                                lock()
                                finish()
                            }
                        }, Modifier.fillMaxWidth(), enabled = !busy)
                        DButton(stringResource(R.string.cancel), { approving = null }, enabled = !busy, variant = BtnVariant.Ghost)
                    }
                    editing -> Editor(data, selected) { updated ->
                        editing = false; selected = null; index = updated
                        if (githubOnly) approving = updated.items.singleOrNull { added -> data.items.none { it.id == added.id } }
                    }
                    else -> {
                        if (githubOnly) Text(stringResource(R.string.conn_choose_hint), style = DshType.s14)
                        DButton(stringResource(R.string.kc_add), { selected = null; editing = true }, Modifier.fillMaxWidth())
                        if (data.items.isEmpty()) Text(stringResource(R.string.kc_empty))
                        else {
                            OutlinedTextField(query, { query = it.take(128) }, Modifier.fillMaxWidth(), singleLine = true,
                                label = { Text(stringResource(R.string.kc_search)) })
                            val rows = data.items.filter {
                                (!githubOnly || it.cli && it.label.lowercase() in setOf("github", "github.com", "gh", "github cli")) &&
                                    (it.label.contains(query, true) || it.account.contains(query, true))
                            }
                            if (rows.isEmpty()) Text(stringResource(R.string.kc_no_result))
                            else SettingsCard {
                                rows.forEachIndexed { i, item ->
                                    val kind = stringResource(if (item.cli) R.string.kc_cli else R.string.kc_site)
                                    SettingsRow(item.label, listOf(kind, item.account).filter { it.isNotBlank() }.joinToString(" · "),
                                        onClick = { if (githubOnly) approving = item else { selected = item; editing = true } }, divider = i > 0)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable private fun Editor(data: KeychainStore.Index, old: KeychainStore.Item?, done: (KeychainStore.Index) -> Unit) {
        var cli by remember { mutableStateOf(old?.cli ?: githubOnly) }
        var label by remember { mutableStateOf(old?.label ?: if (githubOnly) "GitHub" else "") }
        var account by remember { mutableStateOf(old?.account.orEmpty()) }
        var secret by remember { mutableStateOf("") }
        var shown by remember { mutableStateOf<String?>(null) }
        var invalid by remember { mutableStateOf(false) }
        var deleting by remember { mutableStateOf(false) }
        LaunchedEffect(shown != null) { if (shown != null) { delay(10_000); shown = null } }
        if (deleting && old != null) {
            Text(stringResource(R.string.kc_confirm, old.label))
            DButton(stringResource(R.string.kc_delete), { perform({
                if (old.cli) repository.forgetTemporary()
                store.remove(data.revision, old.id)
            }, done) },
                Modifier.fillMaxWidth(), variant = BtnVariant.Danger, enabled = !busy)
            DButton(stringResource(R.string.cancel), { deleting = false }, Modifier.fillMaxWidth(), variant = BtnVariant.Ghost, enabled = !busy)
            return
        }
        if (!githubOnly) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(!cli, { cli = false }, { Text(stringResource(R.string.kc_site)) }, enabled = !busy && old == null)
            FilterChip(cli, { cli = true }, { Text(stringResource(R.string.kc_cli)) }, enabled = !busy && old == null)
        }
        OutlinedTextField(label, { if (it.length <= 128 && it.none { ch -> ch.isISOControl() }) label = it }, Modifier.fillMaxWidth(),
            enabled = !busy && !githubOnly, singleLine = true, label = { Text(stringResource(if (cli) R.string.kc_service else R.string.kc_domain)) })
        OutlinedTextField(account, { if (it.length <= 256 && it.none { ch -> ch.isISOControl() }) account = it }, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.kc_account)) })
        OutlinedTextField(secret, { text ->
            shown = null
            invalid = text.length > 8192 || text.any { it.isISOControl() }
            if (!invalid) secret = text
        },
            Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
            label = { Text(stringResource(if (cli) R.string.kc_token else R.string.kc_password)) },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (invalid) Text(stringResource(R.string.kc_invalid), color = Dsh.colors.error)
        if (old != null) Text(stringResource(R.string.kc_keep), style = DshType.xs13, color = Dsh.colors.labelSecondary)
        shown?.let { Text(it, Modifier.clearAndSetSemantics { }) }
        if (old != null || secret.isNotEmpty()) DButton(stringResource(if (shown == null) R.string.kc_reveal else R.string.kc_hide), {
            if (shown != null) shown = null
            else if (secret.isNotEmpty()) shown = secret
            else if (old != null) perform({ store.reveal(data.revision, old.id) }) { shown = it }
        }, variant = BtnVariant.Ghost, enabled = !busy)
        DButton(stringResource(R.string.save), {
            val name = label; val user = account; val value = secret; val isCli = cli
            shown = null
            perform({
                if (old?.cli == true) repository.forgetTemporary()
                store.save(data.revision, old?.id, isCli, name, user, value)
            }, done)
        }, Modifier.fillMaxWidth(), enabled = !busy && !invalid && label.isNotBlank() && (secret.isNotBlank() || old != null && secret.isEmpty()))
        if (old != null) DButton(stringResource(R.string.kc_delete), { shown = null; deleting = true },
            Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = !busy)
    }
}
