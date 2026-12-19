import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing (S1/S6): no machine paths or literal passwords in the repo.
// Provide via environment or a git-ignored keystore.properties:
//   SREEB_KEYSTORE=/path/to.keystore SREEB_STORE_PASSWORD=...
//   SREEB_KEY_ALIAS=... SREEB_KEY_PASSWORD=...
// The shipped APK keeps the SAME pinned signer cert as v1.0-v1.24 so
// installs update in place and data/session survive; what changed in
// v1.25 is the build type: non-debuggable release with R8.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? =
    providers.environmentVariable(env).orNull ?: keystoreProps.getProperty(prop)
val keystorePath = signingValue("SREEB_KEYSTORE", "storeFile")
val pinnedKeystore = keystorePath?.let { file(it) }
require(pinnedKeystore == null || pinnedKeystore.isFile) {
    "SREEB_KEYSTORE/keystore.properties storeFile does not point to a file" }
val targetAbis = providers.gradleProperty("sreebAbis").orElse("armeabi-v7a,arm64-v8a")

android {
    namespace = "com.mizan.sreebnews"
    compileSdk = 36 // libVLC 3.7.6 AAR metadata requires 36; targetSdk stays 34

    defaultConfig {
        applicationId = "com.mizan.sreebnews"
        minSdk = 26
        targetSdk = 34
        versionCode = 30
        versionName = "1.29"
        ndk {
            abiFilters += targetAbis.get().split(',').map(String::trim)
        }
    }

    signingConfigs {
        if (pinnedKeystore != null) create("pinned") {
            storeFile = pinnedKeystore
            storePassword = signingValue("SREEB_STORE_PASSWORD", "storePassword")
            keyAlias = signingValue("SREEB_KEY_ALIAS", "keyAlias")
            keyPassword = signingValue("SREEB_KEY_PASSWORD", "keyPassword")
        }
    }

    buildTypes {
        debug {
            if (pinnedKeystore != null) signingConfig = signingConfigs.getByName("pinned")
        }
        release {
            // S1: shipped build is non-debuggable (no run-as access to
            // app data / Google session cookies) and R8-minified.
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro")
            if (pinnedKeystore != null) signingConfig = signingConfigs.getByName("pinned")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.0")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    // S3: origin-restricted WebMessage bridge for the embed player.
    val localWebkit = file("libs/webkit-1.11.0.aar")
    if (localWebkit.isFile) implementation(files(localWebkit))
    else implementation("androidx.webkit:webkit:1.11.0")
    // S4: libVLC 3.7.6 (was 3.6.5). Local AAR wins for offline builds
    // when present at the same version; clean checkouts use Maven.
    val localVlc = file("libs/libvlc-all-3.7.6.aar")
    if (localVlc.isFile) implementation(files(localVlc))
    else implementation("org.videolan.android:libvlc-all:3.7.6") {
        // Match the offline build. The published POM pulls stdlib 2.2.10,
        // whose metadata cannot be read by this Kotlin 1.9.24 compiler.
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
    // Flat-file JUnit: offline cache lacks junit metadata descriptors.
    // SHA-256: junit-4.13.2.jar 8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3
    //           hamcrest-core-1.3.jar 66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9
    testImplementation(files("libs/junit-4.13.2.jar", "libs/hamcrest-core-1.3.jar"))
}
