plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.colabmulti"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.colabmulti"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "2.0-gecko"
        // keep the APK smaller: only 64-bit ARM phones
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // If the build fails on a GeckoView API change, pin a specific version here.
    implementation("org.mozilla.geckoview:geckoview:latest.release")
}
