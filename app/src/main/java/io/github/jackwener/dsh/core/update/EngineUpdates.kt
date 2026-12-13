package io.github.jackwener.dsh.core.update

import android.content.Context
import android.content.pm.PackageManager
import io.github.jackwener.dsh.BuildConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.security.cert.CertificateFactory

internal fun updateSigningKeys(context: Context) =
    context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        .signingInfo!!.apkContentsSigners.map {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(it.toByteArray())).publicKey
        }

internal fun engineUpdateStoreRoot(filesDir: File, host: EngineHost) = File(
    filesDir,
    "engine-updates/${host.runtime}/${host.code}/${host.abi}/${host.bundledSha}",
)

internal class EngineUpdates(context: Context) {
    val bundledVersion = context.assets.open("engine-version.txt").bufferedReader().use { it.readText().trim() }
    val host = EngineHost(context.packageName, ApkCheck.installedVersionCode(context), BuildConfig.APP_ABI,
        context.assets.open("engine.sha256").bufferedReader().use { it.readText().trim().substringBefore(' ').lowercase() },
        ANDROID_ENGINE_RUNTIME)
    val supported = EngineUpdateManifest.supports(host, bundledVersion)
    private val keys = updateSigningKeys(context)
    val store = EnginePackageStore(engineUpdateStoreRoot(context.filesDir, host), host, ::verify)
    fun verifyIndex(raw: String) = verifyUpdateIndex(raw, keys)
    private fun verify(raw: String) = EngineUpdateManifest.parse(raw, keys)
    fun selected() = if (supported) store.selected() else null
    fun pending() = if (supported) store.queued() else null
    fun activate() = if (supported) store.activate() else null
}
