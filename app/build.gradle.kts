import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Kunci rilis dibaca dari keystore.properties di root proyek. Berkas itu dan
// release.keystore sengaja tidak di-commit: siapa pun yang memilikinya bisa
// menerbitkan pembaruan atas nama aplikasi ini.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}
val hasSigningKey = keystorePropsFile.exists()

android {
    namespace = "com.gigafc2026.oradohelper"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.gigafc2026.oradohelper"
        minSdk = 26
        targetSdk = 34
        versionCode = 12
        versionName = "1.11"
    }

    signingConfigs {
        create("release") {
            if (hasSigningKey) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile", "release.keystore"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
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
            isShrinkResources = false
            signingConfig = if (hasSigningKey) signingConfigs.getByName("release") else null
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
