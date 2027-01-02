plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Version contract (DEVELOPMENT.md, "Releases"): the tag vMAJOR.MINOR.PATCH or vMAJOR.MINOR.PATCH-rc.N, from
// -PsendVersion= or else the newest v* tag reachable from HEAD. versionCode = MAJOR*1_000_000 + MINOR*10_000 +
// PATCH*100 + (N for rc.N, 99 for a final release); no tag at all gives 0.0.0-dev / 1.
val sendVersionTag: String? = providers.gradleProperty("sendVersion").orNull?.trim()?.takeIf { it.isNotEmpty() }
    ?: providers.exec {
        commandLine("git", "describe", "--tags", "--match", "v*", "--abbrev=0")
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().takeIf { it.isNotEmpty() }

val sendVersion: Pair<String, Int> = sendVersionTag?.let { tag ->
    val parts = requireNotNull(Regex("""v?(\d+)\.(\d+)\.(\d+)(?:-rc\.(\d+))?""").matchEntire(tag)) {
        "Version tag '$tag' is not vMAJOR.MINOR.PATCH or vMAJOR.MINOR.PATCH-rc.N"
    }.groupValues
    val (major, minor, patch) = parts.subList(1, 4).map { it.toInt() }
    val rc = parts[4].takeIf { it.isNotEmpty() }?.toInt()
    require(major <= 2099 && minor < 100 && patch < 100 && (rc == null || rc in 1..98)) {
        "Version tag '$tag' does not fit versionCode (MAJOR <= 2099, MINOR/PATCH < 100, rc.N 1..98)"
    }
    tag.removePrefix("v") to major * 1_000_000 + minor * 10_000 + patch * 100 + (rc ?: 99)
} ?: ("0.0.0-dev" to 1)

// Release signing comes from the environment only (release.yml decodes the owner's keystore or generates a throwaway
// one); without SEND_KEYSTORE_FILE the release build stays unsigned. Nothing secret lives in the repository.
val releaseKeystore: String? = providers.environmentVariable("SEND_KEYSTORE_FILE").orNull?.takeIf { it.isNotBlank() }

fun requiredSigningEnv(name: String): String =
    requireNotNull(providers.environmentVariable(name).orNull?.takeIf { it.isNotEmpty() }) {
        "$name must be set together with SEND_KEYSTORE_FILE"
    }

// Push through Google Play services needs a gateway of the builder's own (push-gateway/README.md). Without both of these
// the build doesn't offer it. Neither is secret: every copy of the app holds them.
val pushGateway: String = providers.environmentVariable("SEND_PUSH_GATEWAY").getOrElse("").trim()
val pushVapid: String = providers.environmentVariable("SEND_PUSH_VAPID").getOrElse("").trim()
require(pushGateway.isEmpty() == pushVapid.isEmpty()) { "Set SEND_PUSH_GATEWAY and SEND_PUSH_VAPID together" }
require(pushGateway.isEmpty() || Regex("https://[A-Za-z0-9.-]+/_matrix/push/v1/notify").matches(pushGateway)) {
    "SEND_PUSH_GATEWAY must be https://<host>/_matrix/push/v1/notify"
}
require(pushVapid.isEmpty() || Regex("[A-Za-z0-9_-]{87}").matches(pushVapid)) { "SEND_PUSH_VAPID must be a public VAPID key" }

android {
    namespace = "dev.send.matrix"
    compileSdk = 37
    // The NDK only provides llvm-strip here (Send has no native code of its own): with it AGP strips debug symbols
    // from the bundled .so files. CI installs this exact version (android.yml, release.yml).
    ndkVersion = "29.0.14206865"

    defaultConfig {
        // The code keeps its old package, dev.send.matrix. Anything a phone knows by one name for all apps, such as the address
        // the browser returns to, has to go by this one.
        applicationId = "io.github.hanthor.samtal"
        minSdk = 34
        // Before this goes to Android 18: WRITE_CONTACTS stops working for apps that target it, so the rows in the
        // phone's contacts (ContactRows.kt) have to move to People Directory or be removed (docs/rfcs/0007).
        targetSdk = 37
        versionCode = sendVersion.second
        versionName = sendVersion.first
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Measures and checks nothing; dev/calls/speed.sh runs it by itself.
        testInstrumentationRunnerArguments["notClass"] = "dev.send.matrix.ZZCallSpeedTest"
        buildConfigField("String", "PUSH_GATEWAY", "\"$pushGateway\"")
        buildConfigField("String", "PUSH_VAPID", "\"$pushVapid\"")
    }
    androidResources {
        // Settings → Language lists what res/values-* holds; localeFilters keeps the libraries' texts to the same.
        generateLocaleConfig = true
        localeFilters += listOf("en", "de", "ru", "zh-rCN", "fr", "sv")
    }
    packaging {
        resources {
            // Dead weight measured in the rc.26 arm64 APK (DEVELOPMENT.md, "APKs, AAB and stores"):
            // the protobuf .proto schemas a library jar carries for reference (42 KB compressed;
            // the generated code embeds its descriptors and nothing reads the schemas at run
            // time) and the coroutines debug-probe table (under 1 KB). android.yml's
            // release-verify job fails if either comes back.
            excludes += setOf("google/protobuf/*.proto", "DebugProbesKt.bin")
        }
    }
    // Screens the web app draws too (shared/README.md).
    sourceSets["main"].kotlin.directories.add("../shared/src")
    lint {
        // A text without its translation yet is shown in English (docs/languages.md).
        warning += "MissingTranslation"
    }
    signingConfigs {
        releaseKeystore?.let { keystorePath ->
            create("release") {
                storeFile = file(keystorePath)
                storePassword = requiredSigningEnv("SEND_KEYSTORE_PASSWORD")
                keyAlias = requiredSigningEnv("SEND_KEY_ALIAS")
                keyPassword = requiredSigningEnv("SEND_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        // Test-only: the release R8 configuration plus proguard-minified-test.pro, signed with the debug key, with the
        // local-Synapse flag and cleartext config from src/minified. release.yml runs the instrumentation suite on it
        // (-PsendTestBuildType=minified) to prove R8 kept everything the SDK, JNA and Element Call reach by reflection.
        create("minified") {
            initWith(getByName("release"))
            proguardFile("proguard-minified-test.pro")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        // Test-only: the release build without R8, signed with the debug key, profileable and allowed the local
        // Synapse (src/benchmark), so :baselineprofile can record a baseline profile of the cold start to the
        // conversation list with class and method names R8 can rewrite for the release build. Never shipped;
        // DEVELOPMENT.md, "Baseline profile".
        create("benchmark") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
    // Per-ABI APKs for sideloading from GitHub Releases, plus a universal one; release.yml passes -PsendAbiSplits=true.
    // Off by default so debug keeps its single app-debug.apk. All split APKs share the tag's versionCode (they are not
    // published to a store side by side). AGP can't build the AAB with splits on, so release.yml builds it in a second
    // invocation without the property; Play splits the AAB per device itself.
    splits {
        abi {
            isEnable = providers.gradleProperty("sendAbiSplits").map { it.toBoolean() }.getOrElse(false)
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }
    // ScreenUiTest renders Send's screens on the JVM (Robolectric) with the app's own fonts and strings.
    // -PsendScreenshots=<folder> also saves what they draw, as PNGs.
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            test.maxHeapSize = "2g"
            providers.gradleProperty("sendScreenshots").orNull?.let { test.systemProperty("send.screenshots", it) }
        }
    }
    testBuildType = providers.gradleProperty("sendTestBuildType").getOrElse("debug")
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    onVariants { variant ->
        if (variant.buildType != "debug") {
            // Release (and the minified test copy of it): ship arm64-v8a, armeabi-v7a and x86_64 only. 32-bit x86 has
            // no matrix-rtc-android core (calls could never work) and no minSdk 34 device needs it; JNA also brings
            // libjnidispatch.so for armeabi, mips and mips64, which Android no longer runs. Applies to APKs and AAB.
            variant.packaging.jniLibs.excludes.addAll("lib/x86/**", "lib/armeabi/**", "lib/mips/**", "lib/mips64/**")
            // Compress the native libraries inside the APKs (the Rust SDK and RTC cores are ~100 MB per ABI
            // uncompressed); the device extracts them on install. APKs Play generates from the AAB keep AGP's default
            // (uncompressed, page-aligned), since useLegacyPackagingFromBundle stays unset.
            variant.packaging.jniLibs.useLegacyPackaging.set(true)
            // Compress the dex in the APKs too, for the same reason: AGP stores it uncompressed when minSdk >= 28
            // (10.6 MB of the 47.7 MB arm64 APK at rc.78, where deflate needs 4.5 MB), so the sideloaded APKs
            // shrink by ~6 MB (~13% of arm64) and the phone extracts the dex on install, as it already does the
            // native libraries. APKs Play generates from the AAB are unaffected; the bundle already compresses it.
            variant.packaging.dex.useLegacyPackaging.set(true)
        }
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.graphics.shapes)
    implementation(libs.compose.material.icons)
    // @Preview annotations in UiPreviews.kt (main) for every build type; ui-tooling itself stays debug-only.
    implementation(libs.compose.tooling.preview)
    implementation(libs.lifecycle.runtime)
    implementation(libs.navigation.compose)
    implementation(libs.matrix.sdk)
    implementation(libs.zxing.embedded)
    implementation(libs.androidx.browser)
    // Saves and reads the recovery key in the phone's password manager; minSdk 34 needs no Play services adapter.
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.core)
    implementation(libs.androidx.core.telecom)
    implementation(libs.androidx.work)
    implementation(libs.androidx.emoji2.emojipicker)
    // Samtal's own baseline profile (src/main/baselineProfiles, recorded by :baselineprofile) and the libraries'
    // (Compose and friends) are merged by AGP into the APK, but a sideloaded APK has no store to install them on
    // the phone: ProfileInstaller does it on first run and after updates, so ART ahead-of-time compiles the
    // startup paths instead of interpreting them until its own profile builds up.
    implementation(libs.androidx.profileinstaller)
    implementation(libs.unifiedpush.connector)
    // Push through Google Play services where no other distributor is installed; free software, no Firebase library.
    implementation(libs.unifiedpush.embedded.fcm)
    // Street maps of shared places, drawn from OpenStreetMap data.
    implementation(libs.maplibre)
    implementation(platform(libs.element.call.bom))
    implementation(libs.element.call.api)
    implementation(libs.element.call.impl)
    implementation(libs.element.call.ui)
    // Used by calls/backend, Element Call's reference bridge to the Matrix SDK.
    implementation(libs.timber)
    implementation(libs.serialization.json)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.uiautomator)
    debugImplementation(libs.compose.ui.test.manifest)
    debugImplementation(libs.compose.tooling)
    add("minifiedImplementation", libs.compose.ui.test.manifest)
}
