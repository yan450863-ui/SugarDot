package io.github.jackwener.dsh.feature.runtime

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.FeedbackHost
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.DRadioButton
import io.github.jackwener.dsh.core.designsystem.choiceTile
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.feature.settings.KeychainWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

private const val APK_MIME = "application/vnd.android.package-archive"

// Request temporary local document access only. Never turn a document into a Linux path.
private class LocalDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun ContentResolver.label(uri: Uri): String = runCatching {
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0)?.take(100) else null
    }
}.getOrNull().orEmpty().ifBlank { "已选择文件" }

private fun ContentResolver.readDocument(uri: Uri) =
    if (uri.scheme == ContentResolver.SCHEME_CONTENT) openInputStream(uri) ?: throw SigningProblem("无法打开所选文件。")
    else throw SigningProblem("请使用系统文件选择器选择本地文件。")

private fun InputStream.digest(): ByteArray {
    val hash = MessageDigest.getInstance("SHA-256")
    use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            hash.update(buffer, 0, size)
        }
    }
    return hash.digest()
}

private fun File.digest() = inputStream().digest()

private fun ContentResolver.copyApk(uri: Uri, temp: File) {
    DataInputStream(readDocument(uri).buffered()).use { input ->
        // A generic SAF picker also lists keystores. Never cache one selected by mistake.
        input.mark(4)
        if (input.readInt() != 0x504b0304) throw SigningProblem("请选择 APK 文件。")
        input.reset()
        temp.outputStream().use { output ->
            val buffer = ByteArray(65536)
            var size = 0L
            val limit = minOf(Int.MAX_VALUE.toLong(), temp.usableSpace / 2 - 16L * 1024 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                if (size > limit) throw SigningProblem("APK 过大或空间不足，请预留两份 APK 的临时空间。")
                output.write(buffer, 0, n)
            }
        }
    }
}

private fun passwordField(context: Context) = EditText(context).apply {
    isSingleLine = true
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
    isSaveEnabled = false
    isSaveFromParentEnabled = false
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    filterTouchesWhenObscured = true
}

private fun EditText.consumePassword(): CharArray = CharArray(length()).also {
    for (index in it.indices) it[index] = text[index]
    text.clear()
}

@Composable
internal fun ReleaseSigningEntry() {
    var open by remember { mutableStateOf(false) }
    DButton(stringResource(R.string.module_sign), { open = true }, variant = BtnVariant.Outline, size = BtnSize.Sm)
    var working by remember { mutableStateOf(false) }
    if (open) Dialog(onDismissRequest = { if (!working) open = false }, properties = DialogProperties(
        dismissOnBackPress = !working, dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        FeedbackHost(newWindow = true) {
            ReleaseSigningDialog(working, { working = it }) { open = false }
        }
    }
}

private class Unsigned(val uri: Uri, val name: String, val file: File, val info: ReleaseInfo, val hash: ByteArray)
private class Signed(val file: File, val cert: String, val hash: ByteArray)

@Composable
private fun ReleaseSigningDialog(busy: Boolean, setBusy: (Boolean) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val host = LocalView.current
    val storeField = remember { passwordField(context) }
    val keyField = remember { passwordField(context) }
    fun clearPasswords() { storeField.text.clear(); keyField.text.clear() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { clearPasswords() }
    var unsigned by remember { mutableStateOf<Unsigned?>(null) }
    var storeUri by remember { mutableStateOf<Uri?>(null) }
    var storeName by remember { mutableStateOf("") }
    var aliases by remember { mutableStateOf(emptyList<String>()) }
    var alias by remember { mutableStateOf<String?>(null) }
    var signed by remember { mutableStateOf<Signed?>(null) }
    var status by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        KeychainWindow.enter()
        val window = (host.parent as? DialogWindowProvider)?.window
        if (Build.VERSION.SDK_INT >= 31) window?.setHideOverlayWindows(true)
        window?.decorView?.filterTouchesWhenObscured = true
        onDispose {
            clearPasswords()
            unsigned?.file?.delete()
            signed?.file?.delete()
            KeychainWindow.leave()
        }
    }

    val feedback = rememberFeedback()
    fun perform(failure: String, action: suspend () -> Unit) {
        if (busy) return
        setBusy(true)
        status = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: SelectSigningAlias) { aliases = e.choices; status = "请选择私钥别名，再重新输入口令。" }
            catch (e: SigningProblem) { status = e.hint }
            catch (_: LinkageError) { status = "当前系统不支持所需的签名组件。" }
            catch (_: Exception) { status = failure }
            finally { setBusy(false) }
            if (saved) feedback.show(context.getString(R.string.saved))
            else if (status.isNotEmpty()) feedback.show(status, error = true)
        }
    }

    val chooseApk = rememberLauncherForActivityResult(remember { LocalDocument() }) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        perform("APK 读取失败，请检查文件及剩余空间。") {
            val temp = File.createTempFile("unsigned-", ".apk", context.cacheDir)
            try {
                val next = withContext(Dispatchers.IO) {
                    resolver.copyApk(uri, temp)
                    Unsigned(uri, resolver.label(uri), temp, ReleaseApk.inspect(temp), temp.digest())
                }
                unsigned?.file?.delete()
                unsigned = next
            } finally { if (unsigned?.file != temp) temp.delete() }
        }
    }
    val chooseStore = rememberLauncherForActivityResult(remember { LocalDocument() }) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        perform("无法读取密钥库名称。") {
            storeName = withContext(Dispatchers.IO) { resolver.label(uri) }
            storeUri = uri
            aliases = emptyList()
            alias = null
        }
    }
    val save = rememberLauncherForActivityResult(remember { ActivityResultContracts.CreateDocument(APK_MIME) }) { uri ->
        val result = signed ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        perform("保存失败，请检查空间，删除不完整文件后重新另存。") {
            if (uri == unsigned?.uri || uri == storeUri || uri.scheme != ContentResolver.SCHEME_CONTENT)
                throw SigningProblem("请选择新的 APK 文件，不能覆盖输入文件。")
            withContext(Dispatchers.IO) {
                if (!result.hash.contentEquals(result.file.digest())) throw SigningProblem("临时 APK 已变化，请关闭后重新签名。")
                val out = resolver.openOutputStream(uri, "wt") ?: throw SigningProblem("无法创建 APK 文件。")
                out.use { target -> result.file.inputStream().use { it.copyTo(target) } }
                val savedHash = runCatching { resolver.readDocument(uri).digest() }.getOrNull()
                    ?: throw SigningProblem("APK 已写入，但文件提供方无法回读，尚未确认保存结果。")
                if (!result.hash.contentEquals(savedHash)) throw SigningProblem("另存文件校验失败，请删除不完整文件并重新另存。")
            }
            saved = true
            status = "已保存并回读校验签名 APK，原文件未修改。"
        }
    }
    fun sign(apk: Unsigned, uri: Uri) {
        perform("签名失败，请核对密钥算法、APK 和剩余空间。") {
            val temp = File.createTempFile("release-", ".apk", context.cacheDir)
            val password = storeField.consumePassword()
            val privatePassword = keyField.consumePassword()
            val selected = alias
            try {
                signed = withContext(Dispatchers.IO) {
                    if (!apk.hash.contentEquals(apk.file.digest())) throw SigningProblem("APK 已变化，请重新选择。")
                    val fingerprint = resolver.readDocument(uri).use {
                        ReleaseApk.sign(apk.file, temp, it, password, privatePassword, selected)
                    }
                    Signed(temp, fingerprint, temp.digest())
                }
            } finally {
                password.fill(Char.MIN_VALUE)
                privatePassword.fill(Char.MIN_VALUE)
                if (signed?.file != temp) temp.delete()
            }
        }
    }

    val colors = Dsh.colors
    val apk = unsigned
    val key = storeUri
    val result = signed
    Column(Modifier.fillMaxWidth().imePadding().background(colors.bgBase, Radius.xl)
        .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.module_sign), style = DshType.l20, color = colors.labelPrimary)
        Text("仅在本机签名。请使用自己的密钥库，更新应用时须使用原签名密钥。口令不会保存。",
            style = DshType.xs13, color = colors.labelSecondary)
        if (result == null) {
            DButton(if (apk == null) "选择未签名的 release APK" else "更换 APK", {
                clearPasswords(); chooseApk.launch(arrayOf("*/*"))
            }, Modifier.fillMaxWidth(), BtnVariant.Outline, enabled = !busy)
        }
        if (apk != null) Text("${apk.name}\n${apk.info.packageName} · 版本号 ${apk.info.versionCode}",
            style = DshType.s14m, color = colors.labelPrimary)
        if (result == null && apk != null) {
            DButton(if (key == null) "选择 .p12 或 .jks 密钥库" else "更换密钥库", {
                clearPasswords(); chooseStore.launch(arrayOf("*/*"))
            }, Modifier.fillMaxWidth(), BtnVariant.Outline, enabled = !busy)
            if (key != null) {
                Text(storeName, style = DshType.xs13m, color = colors.labelSecondary)
                if (aliases.isNotEmpty()) Column(Modifier.selectableGroup()) {
                    for (name in aliases) {
                        val selected = name == alias
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).choiceTile(selected, enabled = !busy) {
                            alias = name
                        }.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(name, Modifier.weight(1f), style = DshType.s14m,
                                color = if (selected) colors.selectedInk else colors.labelPrimary)
                            DRadioButton(selected, null, enabled = !busy)
                        }
                    }
                }
                for ((label, field) in listOf("密钥库口令" to storeField, "私钥口令（相同则留空）" to keyField)) {
                    Text(label, style = DshType.s14, color = colors.labelPrimary)
                    AndroidView(factory = { field }, modifier = Modifier.fillMaxWidth()) {
                        it.setTextColor(colors.labelPrimary.toArgb())
                        it.isEnabled = !busy
                    }
                }
            }
        }
        if (result != null) {
            Text("签名校验通过 · 证书 SHA-256", style = DshType.s14m, color = colors.positiveInk)
            SelectionContainer { Text(result.cert, style = DshType.xs13, color = colors.labelSecondary) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.brandPrimary)
        if (status.isNotEmpty()) Text(status, style = DshType.s14,
            color = if (saved) colors.positiveInk else colors.error)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton(stringResource(if (saved) R.string.prov_done else R.string.close), close, Modifier.weight(1f), BtnVariant.Ghost, enabled = !busy)
            if (apk != null && result != null && !saved) {
                DButton("另存 APK", { save.launch("${apk.info.packageName}-${apk.info.versionCode}-signed.apk") },
                    Modifier.weight(1f), enabled = !busy)
            } else if (apk != null && key != null && !saved) {
                DButton("确认签名", { sign(apk, key) }, Modifier.weight(1f), enabled = !busy && (aliases.isEmpty() || alias != null))
            }
        }
    }
}
