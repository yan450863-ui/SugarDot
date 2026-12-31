import java.net.URI
import java.util.Properties
import java.security.KeyStore
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.room)
}

val releaseConfig = Properties().apply {
    rootProject.file("tools/release.properties").inputStream().use { load(it) }
}

val magpieAssets = providers.gradleProperty("dsh.magpieAssets").orNull
val appAbi = providers.gradleProperty("dsh.abi").orElse("arm64-v8a").get()
val nativeRuntimeDir = file(providers.gradleProperty("dsh.nativeOut").orElse("../toolchains/out/jniLibs").get())
val engineAssetsDir = file(providers.gradleProperty("dsh.engineOut").orElse("../toolchains/out/engine").get())
val updateIndexUrl = releaseConfig.getProperty("updateIndexUrl", "")
require(updateIndexUrl.isEmpty() || (Regex("https://[A-Za-z0-9.-]+/[A-Za-z0-9_./-]+\\.json").matches(updateIndexUrl) &&
    !URI(updateIndexUrl).host.isNullOrBlank() && ".." !in updateIndexUrl)) {
    "updateIndexUrl must be a fixed public HTTPS JSON address"
}
// Public GitHub App identifier, never an OAuth client secret. Separate from feedback.
val repositoryClient = providers.gradleProperty("dsh.githubRepositoryClientId")
    .orElse(providers.environmentVariable("SUGARDOT_GITHUB_REPOSITORY_CLIENT_ID")).orElse("").get()
require(repositoryClient.isEmpty() || Regex("Iv1[.][a-fA-F0-9]{16}|Iv23[A-Za-z0-9]{16}").matches(repositoryClient))
val githubFeedbackClientId = providers.gradleProperty("dsh.githubFeedbackClientId")
    .orElse(providers.environmentVariable("SUGARDOT_GITHUB_FEEDBACK_CLIENT_ID")).orElse("").get()
require(githubFeedbackClientId.isEmpty() || Regex("Iv1\\.[a-fA-F0-9]{16}|Iv23[A-Za-z0-9]{16}").matches(githubFeedbackClientId)) {
    "Use the public client ID of a GitHub App (not a token, secret, or OAuth App ID)"
}
val betaRelay = providers.gradleProperty("dsh.betaRelayUrl").orElse("").get().trimEnd('/')
val betaModel = providers.gradleProperty("dsh.betaModel").orElse("gpt-6.1-terra").get()
val betaModelName = providers.gradleProperty("dsh.betaModelName").orElse("GPT-6.1-Terra").get()
require(betaRelay.isEmpty() || Regex("https://[A-Za-z0-9.-]+(?::[0-9]+)?").matches(betaRelay)) {
    "dsh.betaRelayUrl must be an HTTPS Relay origin"
}
require(listOf(betaModel, betaModelName).all { Regex("[A-Za-z0-9][A-Za-z0-9._:/+ -]{0,127}").matches(it) }) {
    "Invalid beta model identifier or display name"
}

android {
    namespace = "io.github.jackwener.dsh"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = providers.gradleProperty("dsh.applicationId").orElse(releaseConfig.getProperty("applicationId")).get()
        buildConfigField("boolean", "HAS_MAGPIE", (magpieAssets != null).toString())
        buildConfigField("String", "APP_ABI", "\"$appAbi\"")
        buildConfigField("String", "UPDATE_INDEX_URL", "\"$updateIndexUrl\"")
        buildConfigField("String", "GITHUB_REPOSITORY_CLIENT_ID", "\"$repositoryClient\"")
        buildConfigField("String", "GITHUB_FEEDBACK_CLIENT_ID", "\"$githubFeedbackClientId\"")
        buildConfigField("String", "BETA_RELAY_URL", "\"$betaRelay\"")
        buildConfigField("String", "BETA_MODEL_ID", "\"$betaModel\"")
        buildConfigField("String", "BETA_MODEL_NAME", "\"$betaModelName\"")
        minSdk = 29
        targetSdk = 36
        versionCode = providers.gradleProperty("dsh.versionCode").orElse(releaseConfig.getProperty("versionCode")).get().toInt()
        versionName = providers.gradleProperty("dsh.versionName").orElse(releaseConfig.getProperty("versionName")).get()
        ndk { abiFilters += appAbi }
    }

    // All releases use the existing three-app certificate. Credentials stay outside the repository.
    val ecosystemSigningFields = mapOf(
        "storeFile" to "JIAN_ECOSYSTEM_KEYSTORE",
        "storePassword" to "JIAN_ECOSYSTEM_STORE_PASSWORD",
        "keyAlias" to "JIAN_ECOSYSTEM_KEY_ALIAS",
        "keyPassword" to "JIAN_ECOSYSTEM_KEY_PASSWORD",
    )
    val signingProp = { key: String ->
        providers.environmentVariable(ecosystemSigningFields.getValue(key)).orNull?.takeIf { it.isNotBlank() }
    }
    signingProp("storeFile")?.let { path ->
        val password = signingProp("storePassword") ?: error("Missing three-app signing password")
        val alias = signingProp("keyAlias") ?: error("Missing three-app signing alias")
        val keys = KeyStore.getInstance("JKS")
        file(path).inputStream().use { keys.load(it, password.toCharArray()) }
        val certificate = keys.getCertificate(alias) ?: error("Missing three-app signing certificate")
        val actual = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            .joinToString("") { "%02x".format(it) }
        val expected = rootProject.file("tools/signing-certificate.sha256").readText().trim()
        require(actual.equals(expected, ignoreCase = true)) { "Signing certificate differs from the fixed three-app baseline" }
    }
    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
        create("release") {
            storeFile = signingProp("storeFile")?.let { file(it) }
            storePassword = signingProp("storePassword")
            keyAlias = signingProp("keyAlias")
            keyPassword = signingProp("keyPassword")
            // minSdk 29 makes AGP drop v1 (JAR) signing, but some vendor installers, file managers and app stores
            // only look for META-INF signature files and reject the APK as unsigned. Ship v1+v2+v3.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    buildTypes {
        release {
            // Opt in for candidate measurements until device verification is complete.
            val shrink = providers.gradleProperty("dsh.shrinkCandidate").orNull == "true"
            isMinifyEnabled = shrink
            isShrinkResources = shrink
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            proguardFile("src/main/release-signing.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric reaches into java.io.FileDescriptor on JDK 17+.
        unitTests.all { it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/libmagpie.so"
            keepDebugSymbols += "**/libbun.so"
            // require-builtin is replaced by --expose-internals (js/patches/02); never ship the old addon.
            excludes += "**/libdsh_require_builtin.so"
        }
        // Apache MINA SSHD (#51): both jars ship the same Maven dependency listing.
        resources { excludes += "META-INF/DEPENDENCIES" }
    }
    // Native engine (libnode, JNI wrapper, addons, rg) and the dsh engine bundle are built outside Gradle:
    // native/build.sh and js/build-engine.sh. Point these at their output directories.
    sourceSets["main"].jniLibs.directories += nativeRuntimeDir.path
    sourceSets["main"].assets.directories += engineAssetsDir.path
    sourceSets["main"].assets.directories += "../js/packages/prompts/data"
    magpieAssets?.let { sourceSets["main"].assets.directories += it }
}

// AGP silently ignores missing asset directories. A debug APK can replace a user's
// signed install, so check both variants while keeping JVM tests independent.
val verifyPhoneRuntime = tasks.register("verifyPhoneRuntime") {
    val assets = listOf("engine.zip", "engine.sha256", "engine-version.txt",
        "linux-v2/manifest.json", "linux-v2/manifest.json.sig", "linux-v2/layers.json",
        "linux-v2/download.json").map { engineAssetsDir.resolve(it) }
    val libraries = listOf("dshengine", "dshnode", "node", "dshlinux", "proot", "proot-loader",
        "dsh_flock", "dsh_pty", "rg", "bun").map { nativeRuntimeDir.resolve("$appAbi/lib$it.so") }
    val gateway = magpieAssets?.let { file(it).resolve("magpie/sha256.txt") }
    val support = listOf("magpie", "c++_shared", "privacyfilter").map { nativeRuntimeDir.resolve("$appAbi/lib$it.so") }
    val required = assets + libraries + support + listOfNotNull(gateway)
    doLast {
        val missing = required.filterNot { it.isFile && it.length() > 0 }.map { it.name } +
            if (gateway == null) listOf("magpie/sha256.txt") else emptyList()
        check(missing.isEmpty()) {
            "Incomplete SugarDot runtime. Build via tools/build-linux.ps1. Missing: " +
                missing.joinToString()
        }
    }
}
tasks.matching { it.name == "packageDebug" || it.name == "packageRelease" }.configureEach {
    dependsOn(verifyPhoneRuntime)
}

kotlin { jvmToolchain(21) }

room { schemaDirectory("$projectDir/schemas") }

dependencies {
    implementation("com.android.tools.build:apksig:9.4.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    // 用浏览器登录 (#49): the sign-in flow in a Custom Tab when Google refuses the in-app WebView.
    implementation(libs.androidx.browser)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation("io.github.feice11:mochi-compose:0.8.8")
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.viewmodel.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.coil.compose)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation(libs.markdown.m3)
    implementation("dev.snipme:highlights:1.1.0")
    // File transcription stays on the device. The Chinese acoustic model is installed on demand.
    implementation("com.alphacephei:vosk-android:0.3.75")
    testImplementation(libs.junit)
    // Back-stack tests: the real nav graph on a TestNavHostController (Robolectric for the Android framework bits).
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.navigation.testing)
    // Room migration tests on the JVM: the real SQLite engine runs the migration SQL against the exported schemas.
    testImplementation(libs.sqlite.jdbc)
    // Geofences on devices with Play services (background-FGS-start exempt); LocationManager otherwise.
    implementation(libs.play.services.location)
    // PDF text for file_read (Apache-2.0, ~3 MB). BouncyCastle is only needed for encrypted PDFs, which
    // file_read reports as unreadable instead (saves ~8 MB).
    implementation(libs.pdfbox.android) { exclude(group = "org.bouncycastle") }
    // Offline text recognition (Chinese + Latin, bundled model) for custom-drawn screens without readable nodes.
    implementation(libs.mlkit.text.chinese)
    // Remote mode (#51): SSH to a computer that runs dsh (Apache MINA SSHD, Apache-2.0). Ed25519 keys through
    // net.i2p eddsa (CC0, 60 KB) instead of BouncyCastle (~9 MB); curve25519 key exchange where Android has XDH (API 33+).
    implementation(libs.sshd.core) { exclude(group = "org.slf4j", module = "jcl-over-slf4j") }
    implementation(libs.eddsa)
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("com.github.luben:zstd-jni:1.5.7-12") {
        artifact { type = "aar" }
    }
}
