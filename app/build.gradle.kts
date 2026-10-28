plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.gigafc2026.oradohelper"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.gigafc2026.oradohelper"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    lint {
        abortOnError = false
    }
}

// Tanpa dependensi eksternal: seluruh UI memakai API framework Android
// (Activity, LinearLayout, ScrollView, AlertDialog) agar APK kecil dan build cepat.
dependencies {
}
