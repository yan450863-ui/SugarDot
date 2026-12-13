package io.github.jackwener.dsh.core.update

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

sealed interface LocalUpdateState {
    data object Idle : LocalUpdateState
    data object Reading : LocalUpdateState
    data class Ready(val versionName: String, val cancelled: Boolean = false) : LocalUpdateState
    data class AwaitingPermission(val versionName: String) : LocalUpdateState
    data class Installing(val versionName: String, internal val attempt: String) : LocalUpdateState
    data class Failed(val failure: LocalUpdateFailure) : LocalUpdateState
}

sealed interface LocalUpdateFailure {
    data object Read : LocalUpdateFailure
    data object NoSpace : LocalUpdateFailure
    data class Apk(val problem: ApkProblem) : LocalUpdateFailure
    data class AndroidVersion(val requiredApi: Int) : LocalUpdateFailure
    data class Architecture(val expected: String) : LocalUpdateFailure
    data object UnknownSourcesDenied : LocalUpdateFailure
    data class Install(val status: Int, val message: String?) : LocalUpdateFailure
}

internal object LocalApkUpdate {
    class Rejected(val failure: LocalUpdateFailure) : IOException()

    /** Snapshot the system picker's stream. Only the verified private copy goes to the installer. */
    fun stage(context: Context, source: Uri, destination: File, copyBudget: Long): LocalUpdateState.Ready {
        if (source.scheme != ContentResolver.SCHEME_CONTENT) throw Rejected(LocalUpdateFailure.Read)
        if (copyBudget <= 0) throw Rejected(LocalUpdateFailure.NoSpace)
        val input = context.contentResolver.openInputStream(source) ?: throw Rejected(LocalUpdateFailure.Read)
        input.use {
            destination.outputStream().use { out ->
                val buffer = ByteArray(1 shl 16)
                var remaining = copyBudget
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    remaining -= count
                    if (remaining < 0) throw Rejected(LocalUpdateFailure.NoSpace)
                    out.write(buffer, 0, count)
                }
            }
        }

        return LocalUpdateState.Ready(verify(context, destination))
    }

    internal fun verify(context: Context, destination: File, expectedCode: Long? = null): String {
        val archive = ApkCheck.readArchive(context, destination) ?: throw Rejected(LocalUpdateFailure.Apk(ApkProblem.Unreadable))
        val installedSigner = ApkCheck.installed(context) ?: throw Rejected(LocalUpdateFailure.Apk(ApkProblem.Unreadable))
        val apk = archive.info
        ApkCheck.verdict(apk.packageName, apk.longVersionCode, archive.signers, context.packageName,
            ApkCheck.installedVersionCode(context), expectedCode, installedSigner)?.let {
            throw Rejected(LocalUpdateFailure.Apk(it))
        }
        val minSdk = apk.applicationInfo?.minSdkVersion ?: 0
        if (minSdk > Build.VERSION.SDK_INT) throw Rejected(LocalUpdateFailure.AndroidVersion(minSdk))

        val supported = Build.SUPPORTED_ABIS.toList()
        val installedAbi = launcherAbi(File(context.applicationInfo.sourceDir), supported)
            ?: throw Rejected(LocalUpdateFailure.Apk(ApkProblem.Unreadable))
        if (launcherAbi(destination, supported) != installedAbi) throw Rejected(LocalUpdateFailure.Architecture(installedAbi))
        return apk.versionName?.takeIf { it.isNotBlank() } ?: apk.longVersionCode.toString()
    }

    internal fun launcherAbi(apk: File, supported: List<String>): String? = ZipFile(apk).use { zip ->
        supported.firstOrNull { abi ->
            listOf("libnode.so", "libdshengine.so", "libdshnode.so").all { name ->
                zip.getEntry("lib/$abi/$name")?.let { !it.isDirectory && it.size > 0 } == true
            }
        }
    }
}
