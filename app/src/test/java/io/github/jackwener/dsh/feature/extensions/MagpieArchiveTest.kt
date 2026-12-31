package io.github.jackwener.dsh.feature.extensions

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [36])
class MagpieArchiveTest {
    @Test fun dispatchesRequestManifestsAndKeepsDshBundles() {
        val file = File.createTempFile("request", ".zip")
        fun dispatch(path: String, json: String): Boolean {
            ZipOutputStream(file.outputStream()).use {
                it.putNextEntry(ZipEntry(path))
                it.write(json.toByteArray())
            }
            return isRequestArchive(file)
        }
        try {
            assertTrue(dispatch("demo/package.json", """{"magpie":{"hooks":"./hook.ts"}}"""))
            assertTrue(dispatch("package.json", """{"magpie":{"gateway":"./gateway.js"}}"""))
            assertFalse(dispatch("package.json", """{"dsh":{"bundle":"patch.yml"},"magpie":{}}"""))
            assertFalse(dispatch("vendor/demo/package.json", """{"magpie":{}}"""))
        } finally { file.delete() }
    }
}
