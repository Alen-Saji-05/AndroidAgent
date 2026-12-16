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
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // JVM unit tests for the pure-Kotlin agent core. org.json is part of Android
    // but stubbed in unit tests, so tests use the real implementation.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
