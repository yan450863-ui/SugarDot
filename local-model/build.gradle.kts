plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.jackwener.dsh.localmodel"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "io.github.jackwener.dsh.localmodel"
        minSdk = 29
        targetSdk = 36
        versionCode = 6
        versionName = "0.1.5"
        ndk { abiFilters += "arm64-v8a" }
    }
    signingConfigs {
        create("release") {
            storeFile = providers.environmentVariable("JIAN_ECOSYSTEM_KEYSTORE").orNull?.let { file(it) }
            storePassword = providers.environmentVariable("JIAN_ECOSYSTEM_STORE_PASSWORD").orNull
            keyAlias = providers.environmentVariable("JIAN_ECOSYSTEM_KEY_ALIAS").orNull
            keyPassword = providers.environmentVariable("JIAN_ECOSYSTEM_KEY_PASSWORD").orNull
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging.jniLibs {
        useLegacyPackaging = true
        keepDebugSymbols += "**/*.so"
    }
    sourceSets["main"].jniLibs.directories += providers.gradleProperty("localModel.nativeOut")
        .orElse("../toolchains/out/local-model/jniLibs").get()
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation("com.squareup.okhttp3:okhttp:4.12.0") {
        // Kotlin 2.x stdlib already contains the former JDK 7/8 extensions.
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
    }
    implementation("com.squareup.okio:okio:3.18.1")
    testImplementation(libs.junit)
}
