package io.github.jackwener.dsh.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerReleaseTest {
    private val browserHash = "cf8fbb00d21581c3c0a342069c7371c410e1fc3b632ad5d193d125ee156d9c06"
    private val appHash = "e83e4a7be09cb7fbf70c8a53243b1f16c1ca2bf1c2b71bd6abcff7bbccc2cda6"
    private val browser = """{"schema":1,"versionCode":86,"versionName":"2.61",
        "assets":{"${UpdateManifest.ARM64}":{"size":141108758,"sha256":"$browserHash"}}}"""
    private val app = """{"schema":1,"versionCode":50,"versionName":"1.9.3","tag":"app-v1.9.3",
        "apk":{"size":14356215,"sha256":"$appHash","urls":["https://example.org/other.apk"]}}"""

    @Test fun browserSelectsArm64AndBothOfficialMirrors() {
        assertEquals("https://jian.sugardot.top/updates/browser.json", PeerProduct.Browser.manifestUrl)
        val release = PeerProduct.Browser.parse(browser)
        assertEquals(86L, release.code)
        assertEquals(ReleaseAsset(141108758L, browserHash, listOf(
            "https://atomgit.com/yan450863-ui/jian-browser-releases/releases/download/browser-v2.61/jian-browser-2.61-arm64.apk",
            "https://github.com/yan450863-ui/jian-browser/releases/download/browser-v2.61/jian-browser-2.61-arm64.apk",
        ), "apk"), release.asset)
    }

    @Test fun appUsesOnlyTheOfficialReleasePaths() {
        assertEquals("https://jian.sugardot.top/updates/app.json", PeerProduct.App.manifestUrl)
        val release = PeerProduct.App.parse(app)
        assertEquals(50L, release.code)
        assertEquals(ReleaseAsset(14356215L, appHash, listOf(
            "https://atomgit.com/yan450863-ui/jian-app-releases/releases/download/app-v1.9.3/jian-app-1.9.3.apk",
            "https://github.com/yan450863-ui/jian-app/releases/download/app-v1.9.3/jian-app-1.9.3.apk",
        ), "apk"), release.asset)
    }

    @Test fun rejectsWrongProductInvalidDigestSizeAndVersionPath() {
        for (bad in listOf(browser, app.replace(appHash, "abc"), app.replace("14356215", "0"), app.replace("1.9.3", "../other"))) {
            assertTrue(runCatching { PeerProduct.App.parse(bad) }.isFailure)
        }
        assertTrue(runCatching { PeerProduct.Browser.parse(browser.replace(UpdateManifest.ARM64, "x86_64")) }.isFailure)
    }

    @Test fun firstInstallStillRequiresTheCorrectPackageCodeAndCertificate() {
        val release = PeerProduct.App.parse(app)
        val pkg = "cn.jianapp.offline"
        val cert = "7733d5dc51949ba56fb4981bc493dabf" + "fbe2043450113b34d19c2ba94a933910"
        val official = Signers(setOf(cert), listOf(cert))
        assertNull(release.verdict(pkg, 50, official, 0))
        assertEquals(ApkProblem.OtherSigner, release.verdict(pkg, 50, Signers(setOf(appHash), listOf(appHash)), 0))
        assertTrue(release.verdict("cn.jianbrowser.smartcookielab", 50, official, 0) is ApkProblem.OtherPackage)
        assertTrue(release.verdict(pkg, 49, official, 0) is ApkProblem.WrongVersion)
        assertTrue(release.verdict(pkg, 50, official, 55) is ApkProblem.NotNewer)
    }
}
