// Not shipped: a small app with the awkward screens Phone Eye must cope with.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.phoneeye.playground"
    compileSdk = 35
    defaultConfig { applicationId = "com.phoneeye.playground"; minSdk = 30; targetSdk = 35; versionCode = 1; versionName = "1" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
