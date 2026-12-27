import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// ---------------------------------------------------------------------------
// Build-time configuration (never hard-code server URLs or signing keys here).
//
// Resolution order: local.properties -> -P gradle property -> environment var -> default.
//   MEETMIND_BASE_URL_DEBUG=http://10.0.2.2:8080/
//   MEETMIND_BASE_URL_RELEASE=https://api.example.com/
//   MEETMIND_KEYSTORE_FILE=C:/keys/release.jks
//   MEETMIND_KEYSTORE_PASSWORD=****
//   MEETMIND_KEY_ALIAS=meetmind
//   MEETMIND_KEY_PASSWORD=****
// ---------------------------------------------------------------------------
val localBuildProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun buildValue(key: String, default: String): String =
    localBuildProperties.getProperty(key)
        ?: System.getenv(key)
        ?: default

val baseUrlDebug = providers.gradleProperty("MEETMIND_BASE_URL_DEBUG").orNull
    ?: buildValue("MEETMIND_BASE_URL_DEBUG", "http://10.0.2.2:8080/")
val baseUrlRelease = providers.gradleProperty("MEETMIND_BASE_URL_RELEASE").orNull
    ?: buildValue("MEETMIND_BASE_URL_RELEASE", "https://api.meetmind.app/")
val releaseKeystorePath = providers.gradleProperty("MEETMIND_KEYSTORE_FILE").orNull
    ?: buildValue("MEETMIND_KEYSTORE_FILE", "")

// A release APK that points at a non-existent host or is signed with the debug key
// must never be shipped silently. Both are logged loudly at configuration time.
val placeholderReleaseUrl = baseUrlRelease.contains("api.meetmind.app")
if (placeholderReleaseUrl) {
    logger.warn(
        "[MeetMind] MEETMIND_BASE_URL_RELEASE is not set — the release build will target " +
            "$baseUrlRelease (placeholder). Set it in local.properties or via -P for a real deployment."
    )
}
if (releaseKeystorePath.isBlank()) {
    logger.warn(
        "[MeetMind] MEETMIND_KEYSTORE_FILE is not set — the release build will be signed with the " +
            "debug keystore and must not be uploaded to a store."
    )
}
if (!file("google-services.json").exists()) {
    logger.warn(
        "[MeetMind] app/google-services.json is missing — Firebase Cloud Messaging push delivery " +
            "is disabled in this build. Add the file from the Firebase console to enable push."
    )
}

android {
    namespace = "com.developer_rahul.meetmind_ai"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.developer_rahul.meetmind_ai"
        minSdk = 28
        targetSdk = 35
        versionCode = buildValue("MEETMIND_VERSION_CODE", "1").toIntOrNull() ?: 1
        versionName = buildValue("MEETMIND_VERSION_NAME", "1.0")
        multiDexEnabled = true

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Defaults target the emulator loopback; override for real devices / prod.
        buildConfigField("String", "BASE_URL", "\"$baseUrlDebug\"")
        // Release builds must not allow cleartext HTTP; debug builds keep it for local servers.
        manifestPlaceholders["networkSecurityConfig"] = "@xml/network_security_config_debug"
    }

    signingConfigs {
        create("release") {
            if (releaseKeystorePath.isNotBlank() && file(releaseKeystorePath).exists()) {
                storeFile = file(releaseKeystorePath)
                storePassword = providers.gradleProperty("MEETMIND_KEYSTORE_PASSWORD").orNull
                    ?: buildValue("MEETMIND_KEYSTORE_PASSWORD", "")
                keyAlias = providers.gradleProperty("MEETMIND_KEY_ALIAS").orNull
                    ?: buildValue("MEETMIND_KEY_ALIAS", "")
                keyPassword = providers.gradleProperty("MEETMIND_KEY_PASSWORD").orNull
                    ?: buildValue("MEETMIND_KEY_PASSWORD", "")
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("String", "BASE_URL", "\"$baseUrlDebug\"")
            manifestPlaceholders["networkSecurityConfig"] = "@xml/network_security_config_debug"
        }
        release {
            // HTTPS is mandatory in production builds.
            buildConfigField("String", "BASE_URL", "\"$baseUrlRelease\"")
            manifestPlaceholders["networkSecurityConfig"] = "@xml/network_security_config"
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSigning = signingConfigs.getByName("release")
            // Fall back to the debug key only when no release keystore is configured,
            // so that local/CI verification builds still succeed.
            signingConfig = if (releaseSigning.storeFile != null) releaseSigning else signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            keepDebugSymbols.add("**/*.so")
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {
        // Lint runs as its own CI task; it must not block or need extra artifacts
        // when assembling a release build.
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    // Networking
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)

    // Security
    implementation(libs.androidx.security.crypto)
    // App lock (biometric / device credential)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment.ktx)

    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)

    // WebRTC & SFU Media (LiveKit SFU Android SDK & WebRTC)
    implementation(libs.livekit.android)
    implementation(libs.livekit.android.compose)
    implementation(libs.webrtc)
    implementation(libs.stream.webrtc.ui)
    implementation(libs.stream.webrtc.compose)

    // Firebase
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging.ktx)
    implementation(libs.firebase.analytics.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
