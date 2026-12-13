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

internal class EngineUpdates(context: Context) {
    val host = EngineHost(context.packageName, ApkCheck.installedVersionCode(context), BuildConfig.APP_ABI,
        context.assets.open("engine.sha256").bufferedReader().use { it.readText().trim().substringBefore(' ') })
    val store = EnginePackageStore(File(context.filesDir, "engine-updates"))
    private val keys = updateSigningKeys(context)
    fun verifyIndex(raw: String) = verifyUpdateIndex(raw, keys)
    fun verify(raw: String) = EngineUpdateManifest.parse(raw, keys)
    fun selected() = store.selected(host, ::verify)
    fun pending() = store.queued(host, ::verify)
    fun activate() = store.activate(host, ::verify)
}
