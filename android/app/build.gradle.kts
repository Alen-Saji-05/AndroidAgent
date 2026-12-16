plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.group17.agent"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.group17.agent"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
        // Phones are ARM. Vosk ships ~10 MB of native code per CPU type, so
        // leave out x86/MIPS (old emulators; newer ones translate ARM).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    // Compose compiler matching Kotlin 1.9.24 (Compose–Kotlin compatibility map).
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
}

dependencies {
    // UI: Jetpack Compose + Material 3 (redesign: docs/android-redesign-prompt.md).
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")
    // Optional "Hey Agent" wake word: Vosk, offline, no account (D32).
    implementation("com.alphacephei:vosk-android:0.3.75")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("androidx.savedstate:savedstate-ktx:1.2.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // JVM unit tests for the pure-Kotlin agent core. org.json is part of Android
    // but stubbed in unit tests, so tests use the real implementation.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
