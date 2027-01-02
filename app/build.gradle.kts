plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uz.hoqonshukur.jarvis"
    compileSdk = 34

    defaultConfig {
        applicationId = "uz.hoqonshukur.jarvis"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.5-PRO-CloudVoice"
    }

    signingConfigs {
        getByName("debug") {
            val ks = file("jarvis-dev.jks")
            if (ks.exists()) {
                storeFile = ks
                storePassword = System.getenv("JARVIS_KS_PASS") ?: "jarvis2027"
                keyAlias = "jarvis"
                keyPassword = System.getenv("JARVIS_KS_PASS") ?: "jarvis2027"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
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

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
