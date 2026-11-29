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
        versionCode = 25
        versionName = "0.7.5"
        // doar procesoarele telefoanelor moderne => aplicație mai mică
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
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
    testOptions {
        unitTests.all {
            it.testLogging {
                events("passed", "failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                showStandardStreams = true
            }
        }
    }
}

dependencies {
    // Citirea textului de pe ecran (numerele de pe porți, butoane), direct pe telefon, fără internet.
    implementation("com.google.mlkit:text-recognition:16.0.1")

    // teste automate (rulează pe GitHub la fiecare compilare)
    testImplementation("junit:junit:4.13.2")
}
