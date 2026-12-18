plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val requestedKeystore = providers.environmentVariable("SREEB_KEYSTORE").orNull
val pinnedKeystore = requestedKeystore?.let { file(it) }
    ?: file("/home/hatch/workspace/.keystores/sreebnews-debug.keystore").takeIf { it.isFile }
require(pinnedKeystore == null || pinnedKeystore.isFile) { "SREEB_KEYSTORE does not point to a file" }
val targetAbis = providers.gradleProperty("sreebAbis").orElse("armeabi-v7a,arm64-v8a")

android {
    namespace = "com.mizan.sreebnews"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.mizan.sreebnews"
        minSdk = 26
        targetSdk = 34
        versionCode = 25
        versionName = "1.24"
        ndk {
            abiFilters += targetAbis.get().split(',').map(String::trim)
        }
    }

    signingConfigs {
        if (pinnedKeystore != null) create("pinnedDebug") {
            storeFile = pinnedKeystore
            storePassword = "android"
            keyAlias = "sreebnews"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            if (pinnedKeystore != null) signingConfig = signingConfigs.getByName("pinnedDebug")
        }
        release {
            isMinifyEnabled = false
            if (pinnedKeystore != null) signingConfig = signingConfigs.getByName("pinnedDebug")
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
    // Keep the cached AAR usable for offline builds; clean checkouts resolve the same version.
    val localVlc = file("libs/libvlc-all-3.6.5.aar")
    if (localVlc.isFile) implementation(files(localVlc))
    else implementation("org.videolan.android:libvlc-all:3.6.5")
    // Flat-file JUnit: offline cache lacks junit metadata descriptors.
    testImplementation(files("libs/junit-4.13.2.jar", "libs/hamcrest-core-1.3.jar"))
}
