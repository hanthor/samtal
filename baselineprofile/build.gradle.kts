plugins {
    alias(libs.plugins.android.test)
}

// Records Samtal's baseline profile (DEVELOPMENT.md, "Baseline profile"): a test-only module that drives the
// app's `benchmark` build type on a device and dumps ART's profile of the journey. It is never shipped, and
// nothing in :app depends on it; the recorded profile is committed under app/src/main/baselineProfiles.
android {
    namespace = "dev.send.matrix.baselineprofile"
    compileSdk = 37

    defaultConfig {
        minSdk = 34
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        // Matches the app's benchmark build type, which is what gets installed and driven.
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.test.junit)
    implementation(libs.androidx.test.runner)
}
