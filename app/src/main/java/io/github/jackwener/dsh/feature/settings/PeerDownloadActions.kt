package io.github.jackwener.dsh.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.ecosystem.ConnectedApp
import io.github.jackwener.dsh.core.update.AllSourcesFailed
import io.github.jackwener.dsh.core.update.ApkCheck
import io.github.jackwener.dsh.core.update.DigestMismatch
import io.github.jackwener.dsh.core.update.HttpUpdateNet
import io.github.jackwener.dsh.core.update.PeerProduct
import io.github.jackwener.dsh.core.update.ReleaseDownloader
import io.github.jackwener.dsh.core.update.UpdateManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface PeerDownload {
    data object Idle : PeerDownload
    data class Running(val source: String? = null, val percent: Int = 0) : PeerDownload
    data class Ready(val version: String, val file: File) : PeerDownload
    data class Failed(val message: Int) : PeerDownload
}

private class PeerDownloadModel(private val context: Context, private val product: PeerProduct) : ViewModel() {
    val state = MutableStateFlow<PeerDownload>(PeerDownload.Idle)

    private fun installedCode(): Long = try {
        context.packageManager.getPackageInfo(product.packageName, 0).longVersionCode
    } catch (_: PackageManager.NameNotFoundException) { 0L }

    private val net = HttpUpdateNet("SugarDot/${BuildConfig.VERSION_NAME}")
    private fun latestRelease() = product.parse(net.text(product.manifestUrl))

    suspend fun hasUpdate() = withContext(Dispatchers.IO) {
        try {
            val installed = installedCode()
            installed > 0 && latestRelease().code > installed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { false }
    }

    fun download(onCurrent: () -> Unit) {
        if (state.value is PeerDownload.Running) return
        state.value = PeerDownload.Running()
        viewModelScope.launch(Dispatchers.IO) {
            var failure = R.string.peer_apk_manifest_error
            try {
                val release = latestRelease()
                if (release.code <= installedCode()) {
                    state.value = PeerDownload.Idle
                    withContext(Dispatchers.Main) { onCurrent() }
                    return@launch
                }
                failure = R.string.peer_apk_download_error
                // ReleaseDownloader prunes old files, so each product needs its own cache.
                val dir = File(context.cacheDir, "peer-apks/${product.id}")
                var source: String? = null
                val file = ReleaseDownloader(net).download(release.asset, dir, onProgress = { done, total ->
                    state.value = PeerDownload.Running(source, (done * 100 / total).toInt())
                }, onAttempt = { url, _ ->
                    source = if (url.startsWith("https://atomgit.com/")) "AtomGit" else "GitHub"
                })
                failure = R.string.upd_bad_digest
                val archive = checkNotNull(ApkCheck.readArchive(context, file))
                val info = archive.info
                check(release.verdict(info.packageName, info.longVersionCode, archive.signers, installedCode()) == null)
                check(info.versionName == release.name)
                state.value = PeerDownload.Ready(release.name, file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val mismatch = e is AllSourcesFailed && e.failures.any { it.second is DigestMismatch }
                state.value = PeerDownload.Failed(if (mismatch) R.string.upd_bad_digest else failure)
            }
        }
    }
}

@Composable
internal fun PeerAppRow(app: ConnectedApp, connected: Boolean, onOpen: (() -> Unit)?) {
    val product = PeerProduct.entries.first { it.packageName == app.packageName }
    val compatible = product != PeerProduct.Browser || UpdateManifest.ARM64 in Build.SUPPORTED_ABIS
    val context = LocalContext.current
    val model = viewModel<PeerDownloadModel>(key = "peer-apk-${product.id}-${app.updatedAt}") {
        PeerDownloadModel(context.applicationContext, product)
    }
    val state by model.state.collectAsStateWithLifecycle()
    var updateAvailable by remember(model) { mutableStateOf(false) }
    if (app.version != null && app.trusted && compatible) {
        LaunchedEffect(model) { updateAvailable = model.hasUpdate() }
    }
    val feedback = rememberFeedback()
    fun download() {
        if (!compatible) return feedback.show(context.getString(R.string.peer_apk_arm64), error = true)
        val request = feedback.begin()
        model.download {
            updateAvailable = false
            feedback.show(context.getString(R.string.peer_apk_current), request = request)
        }
    }
    SettingsRow(app.name, stringResource(if (connected) R.string.conn_connected else R.string.conn_missing),
        onClick = onOpen,
        leading = { key(app.updatedAt) { ExperienceIcon(app.packageName) } },
        trailing = {
            if (state == PeerDownload.Idle && (app.version == null || (app.trusted && updateAvailable))) {
                DButton(stringResource(if (app.version == null) R.string.upd_install else R.string.upd_update),
                    ::download, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
        })
    if (app.version != null && !app.trusted) return
    if (state == PeerDownload.Idle) return
    Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 12.dp)) {
        when (val current = state) {
            PeerDownload.Idle -> Unit
            is PeerDownload.Running -> {
                val c = Dsh.colors
                if (current.source == null) {
                    PeerNote(if (current.percent == 100) R.string.upd_verifying else R.string.peer_apk_selecting)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.brandPrimary, trackColor = c.bgModule)
                } else {
                    Text(stringResource(R.string.peer_apk_progress, current.source, current.percent),
                        style = DshType.s14, color = c.labelPrimary)
                    LinearProgressIndicator(progress = { current.percent / 100f }, modifier = Modifier.fillMaxWidth(),
                        color = c.brandPrimary, trackColor = c.bgModule)
                    if (current.percent == 100) PeerNote(R.string.upd_verifying)
                }
            }
            is PeerDownload.Failed -> {
                PeerNote(current.message, error = true)
                DButton(stringResource(R.string.retry), ::download, variant = BtnVariant.Outline)
            }
            is PeerDownload.Ready -> PeerInstaller(current, ::download)
        }
    }
}

@Composable
private fun PeerInstaller(ready: PeerDownload.Ready, retry: () -> Unit) {
    val context = LocalContext.current
    var error by remember(ready) { mutableStateOf<Int?>(null) }
    fun install() {
        if (!ready.file.isFile) {
            retry()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", ready.file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            error = null
        } catch (_: RuntimeException) { error = R.string.peer_apk_install_error }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install() else error = R.string.peer_apk_permission
    }
    error?.let { PeerNote(it, error = true) }
    DButton(stringResource(R.string.peer_apk_install, ready.version), {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else try {
            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
        } catch (_: RuntimeException) { error = R.string.peer_apk_permission }
    })
}

@Composable
private fun PeerNote(message: Int, error: Boolean = false) {
    Text(stringResource(message), style = DshType.xs13, color = if (error) Dsh.colors.error else Dsh.colors.labelSecondary)
}
