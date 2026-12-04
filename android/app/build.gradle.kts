import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Release signing details live in android/keystore.properties, which is git-ignored.
// Without that file, release builds stay unsigned (and dev builds never need it).
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

// Quiet reading (QuietReading.kt) hides online, typing and read status, which Telegram's API terms
// forbid (1.4), so published builds don't have it. The owner keeps it for personal use: android/local.properties
// (git-ignored) with tgflip.quietReading=true turns it on in dev builds made on the owner's PC, whose version then
// ends in "-dev-personal" so such a build is never mistaken for one to publish. -Ptgflip.quietReading=false
// on the command line turns it off for a dev APK that goes on a release page.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val personalQuietReading = (findProperty("tgflip.quietReading") as String?
    ?: localProperties.getProperty("tgflip.quietReading")) == "true"

android {
    namespace = "com.q43b.tgflip"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.q43b.tgflip"
        minSdk = 24
        targetSdk = 37
        // versionCode must go up with every release, or Android won't install it as an update.
        // versionName matches the git tag, without the "v" (tag v0.1.0-alpha).
        versionCode = 66
        versionName = "2.0.1"
        // The era's name, shown after the version (from 0.13.0-beta): Almost Liquid for
        // 0.13.0-beta to 0.17.0-beta, Melted from 1.0.0, Plasma from 2.0.0; release titles use it too
        buildConfigField("String", "CODENAME", "\"Plasma\"")
        buildConfigField("boolean", "QUIET_READING", "false")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
            signingConfig = signingConfigs.findByName("release")
        }
        // Dev builds are a separate app ("Dpadgram (dev)", its own name in src/debug),
        // so they install next to the release instead of clashing with its signing key
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = if (personalQuietReading) "-dev-personal" else "-dev"
            buildConfigField("boolean", "QUIET_READING", personalQuietReading.toString())
        }
    }
    // Direct mode's native libraries (docs/direct-mode-plan.md), built in WSL and git-ignored, so a fresh
    // clone runs their build scripts first: TDLib (android/tdlib/build.sh: the library and its generated
    // Java) and the animated stickers (android/stickeranim/build.sh). Every build since 2.0.
    sourceSets {
        getByName("main") {
            jniLibs.directories.add("../tdlib/libs")
            jniLibs.directories.add("../stickeranim/libs")
            jniLibs.directories.add("../tgcalls/libs")
            java.directories.add("../tdlib/java")
            // Voice calls (CallFeature.kt): tgcalls + WebRTC, and WebRTC's Java side
            // (android/tgcalls/build.sh; git-ignored too; docs/calls-plan.md)
            java.directories.add("../tgcalls/java")
        }
    }
    // One APK per CPU type: the native libraries are big, and each phone needs only its own.
    // armeabi-v7a = 32-bit phones (the Kyocera), arm64-v8a = every recent phone (the Pixel 8 Pro
    // has no 32-bit support at all, so the 32-bit APK can't be installed there).
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }
    buildFeatures {
        buildConfig = true  // BuildConfig.VERSION_NAME, sent to the server
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.okhttp)
    // Shrinking videos on the phone before sending (VideoOptimizer), with its video chip
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    // Direct mode's QR login
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}