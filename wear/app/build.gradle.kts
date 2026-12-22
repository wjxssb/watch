plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "io.ocwatch.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "io.ocwatch.app"
        minSdk = 30
        targetSdk = 36
        versionCode = 55
        versionName = "1.6.19"
    }

    // One APK per CPU family keeps the watch install small (the embedded
    // Tailscale node is ~19 MB per ABI). Galaxy Watch8 is armeabi-v7a.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            // -PreadableNames: the release build with its names as they are written, to record the start profile with
            // (scripts/record-profile.sh). Never for a release.
            val shrink = !providers.gradleProperty("readableNames").isPresent
            isMinifyEnabled = shrink
            isShrinkResources = shrink
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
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
    // Game streaming core (moonlight-common-c with its JNI glue, GPL-3.0): see src/main/jni and
    // scripts/fetch-moonlight.sh, which puts the pinned sources and prebuilt Opus/OpenSSL in place.
    ndkVersion = "28.2.13676358"
    packaging {
        resources { excludes += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") }
    }
    externalNativeBuild {
        ndkBuild { path = file("src/main/jni/Android.mk") }
    }
    // The store is tested on the PC (HeardAndReadTest): what it asks of Android there says nothing instead of failing.
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // Only to hold the app's own pairing certificate and cipher against (SelfSignedTest); it is no part of the app.
    testImplementation("org.bouncycastle:bcprov-jdk18on:1.85.2")
    testImplementation("org.bouncycastle:bcpkix-jdk18on:1.85")
    // -PtsnodeAar=<file>: a test build of the library (its own control server; see tsnode.go), never for a release.
    implementation(files(providers.gradleProperty("tsnodeAar").getOrElse("libs/tsnode.aar")))

    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")

    implementation("androidx.wear.compose:compose-material3:1.7.2")
    implementation("androidx.wear.compose:compose-foundation:1.7.2")
    implementation("androidx.wear.compose:compose-navigation:1.7.2")
    implementation("androidx.wear:wear-input:1.2.0")
    implementation("androidx.wear:wear-ongoing:1.1.0")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.19.1")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // Terminal emulation (xterm state machine and screen buffer) for the PTY screen.
    implementation("com.github.termux.termux-app:terminal-emulator:v0.118.0")
    implementation("com.google.zxing:core:3.5.4")
    // Game streaming (moonlight-android's Java side): SPS fix-ups for the decoder.
    implementation("org.jcodec:jcodec:0.2.5")
}
