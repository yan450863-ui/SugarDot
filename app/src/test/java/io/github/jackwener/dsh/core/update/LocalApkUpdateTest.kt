package io.github.jackwener.dsh.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalApkUpdateTest {
    @get:Rule val temp = TemporaryFolder()

    private fun apk(vararg entries: String): File = temp.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for (path in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }
    }

    @Test fun selectsNativeNodeInDeviceAbiOrder() {
        val both = apk(*listOf("arm64-v8a", "x86_64").flatMap { abi ->
            listOf("libnode.so", "libdshengine.so", "libdshnode.so").map { "lib/$abi/$it" }
        }.toTypedArray())
        assertEquals("x86_64", LocalApkUpdate.launcherAbi(both, listOf("x86_64", "arm64-v8a")))
        assertEquals("arm64-v8a", LocalApkUpdate.launcherAbi(both, listOf("arm64-v8a")))
    }

    @Test fun rejectsPartialNodeAndLegacyLinuxLaunchers() {
        val x86 = apk("lib/x86_64/libdshlinux.so", "lib/arm64-v8a/libnode.so", "assets/lib/arm64-v8a/libdshlinux.so")
        assertNull(LocalApkUpdate.launcherAbi(x86, listOf("arm64-v8a")))
        assertNull(LocalApkUpdate.launcherAbi(apk("lib/arm64-v8a/libdshlinux.so"), listOf("arm64-v8a")))
    }
}
