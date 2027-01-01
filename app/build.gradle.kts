plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.metavitae.camufauna"
    compileSdk = 34
    defaultConfig {
        // Camufauna Lab: the first AR test (versus, pass-and-play on one phone)
        applicationId = "com.metavitae.camufauna"
        minSdk = 29
        targetSdk = 34
        versionCode = 37
        versionName = "0.9.24"
    }
    // Test-only key (not a release key) kept in the repo so every CI build installs over the last one.
    signingConfigs {
        getByName("debug") {
            storeFile = file("camufauna-debug.jks")
            storePassword = "android"
            keyAlias = "camufauna"
            keyPassword = "android"
        }
    }
    buildTypes { getByName("debug") { signingConfig = signingConfigs.getByName("debug") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.google.ar:core:1.44.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
