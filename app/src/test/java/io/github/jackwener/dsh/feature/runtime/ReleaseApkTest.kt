package io.github.jackwener.dsh.feature.runtime

import com.android.apksig.ApkVerifier
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.UUID

class ReleaseApkTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun signWithTemporaryPkcs12() = checkSigning("PKCS12")
    @Test fun signWithTemporaryJksAndSeparatePassword() = checkSigning("JKS")

    private fun checkSigning(type: String) {
        val apk = temp.newFile("unsigned.apk").apply { writeBytes(Base64.getDecoder().decode(FIXTURE)) }
        val release = ReleaseApk.inspect(apk)
        assertEquals("local.release.fixture", release.packageName)
        assertEquals(42L, release.versionCode)
        val store = File(temp.root, "test.store")
        val output = File(temp.root, "signed.apk")
        val password = UUID.randomUUID().toString()
        val keyPassword = if (type == "JKS") UUID.randomUUID().toString() else password
        val tool = File(System.getProperty("java.home"), "bin/keytool" + if (File.separatorChar == '/') "" else ".exe")
        val process = ProcessBuilder(tool.path, "-genkeypair", "-alias", "temporary", "-keyalg", "RSA", "-keysize", "2048",
            "-storetype", type, "-keystore", store.path, "-storepass:env", "TEST_STORE", "-keypass:env", "TEST_KEY",
            "-validity", "2", "-dname", "CN=Temporary fixture", "-noprompt").apply {
            environment()["TEST_STORE"] = password
            environment()["TEST_KEY"] = keyPassword
        }.redirectErrorStream(true).start()
        process.inputStream.use { it.readBytes() }
        assertEquals(0, process.waitFor())
        fun sign(pass: String, key: String): String {
            val chars = pass.toCharArray()
            val entry = key.toCharArray()
            try {
                return store.inputStream().use { ReleaseApk.sign(apk, output, it, chars, entry, null) }
            } finally {
                assertTrue(chars.all { it == Char.MIN_VALUE } && entry.all { it == Char.MIN_VALUE })
            }
        }
        assertThrows(SigningProblem::class.java) { sign("wrong", keyPassword) }
        if (type == "JKS") assertThrows(SigningProblem::class.java) { sign(password, "wrong") }
        assertFalse(output.exists())
        assertEquals(95, sign(password, if (type == "JKS") keyPassword else "").length)
        val result = ApkVerifier.Builder(output).build().verify()
        assertTrue(result.isVerified && result.isVerifiedUsingV2Scheme && result.isVerifiedUsingV3Scheme)
        assertThrows(SigningProblem::class.java) { ReleaseApk.inspect(output) }
        assertArrayEquals(Base64.getDecoder().decode(FIXTURE), apk.readBytes())
    }

    // aapt2 link, manifest only, minSdk 24, targetSdk 36, hasCode=false, debuggable=false. No keys or app code.
    private companion object {
        const val FIXTURE =
            "UEsDBAAAAAAIAAAAIQC0we+rxQEAAHgEAAATAAAAQW5kcm9pZE1hbmlmZXN0LnhtbJWSvW4TQRSFz6zz4xCH2BGgoFBCY4lEVE" +
            "gpQ0OBaJCo2cROYiVrr3YdlDJVniIFD0DBM/AoKfMAVEjw3csYb1ZrCWZ0tLNn7j3nzp1pqa3LJSnomb4kUk/z8amy3gJ98BYc" +
            "gmvwFdyCO/ATPAnSGNyAb+A7+AH66K7qVKlKvdFEAw2JfuDfQ13ohJmyOnd+Q5lGGusD+2f6CFeQNyJvzO66Pt9j5npdTVEp0B" +
            "qyas7u6YhVphzG3Jqjnv5D1Mx3jGfm/ole6bXspCnsgNgJsQOvOUUrR2uEckp1M6c+XZkyc+1rj1myf4pa5r3arSntxrr2XO+M" +
            "b0Fs6f/3HR/jNXGvc7Isys5hmkP+j4m6xPXCd8QLyFxhxI7pTf0UOdwRLql3VNr2E1j1x2gX5BygYB0aLOjN/+S8/9vHNhGl1/" +
            "ESWOdtXIW2nvPtKIRN0ElC2AE5KJZDKIFCF0d7y9IvRttfGTcDf1PhbXRYP2KuxPdtca15XrcfueUK9yJyK94fq1St1bi/4ff8" +
            "h1uP3MNarq03K1wv1vauVls31pZUaksqeduRW6pw1ptW7fwzrSaPtQYPzfW2ZlyocU0eawt463FYcCe/AVBLAwQAAAAAAAAAAC" +
            "EAC1A2EygAAAAoAAAADgACAHJlc291cmNlcy5hcnNjAAACAAwAKAAAAAAAAAABABwAHAAAAAAAAAAAAAAAAAEAABwAAAAAAAAA" +
            "UEsBAgAAAAAAAAgAAAAhALTB76vFAQAAeAQAABMAAAAAAAAAAAAAAAAAAAAAAEFuZHJvaWRNYW5pZmVzdC54bWxQSwECAAAAAA" +
            "AAAAAAACEAC1A2EygAAAAoAAAADgAAAAAAAAAAAAAAAAD2AQAAcmVzb3VyY2VzLmFyc2NQSwUGAAAAAAIAAgB9AAAATAIAAAAA"
    }
}
