plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ro.aigaming.agent"
    compileSdk = 35

    defaultConfig {
        applicationId = "ro.aigaming.agent"
        minSdk = 26          // Android 8.0+
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
    }

    // Aceeași cheie de semnare la fiecare compilare => actualizările se instalează peste
    // versiunea veche, fără dezinstalare (și fără să pierzi permisiunile/memoria AI-ului).
    signingConfigs {
        create("shared") {
            storeFile = file("agent-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// Fără biblioteci externe: doar Android + Kotlin => compilare simplă și aplicație mică.
dependencies {}
