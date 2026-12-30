plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.jojo.pebbleshutter"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.jojo.pebbleshutter"
        minSdk = 26
        targetSdk = 36
        versionCode = 22
        versionName = "0.20-preview"
    }

    buildTypes {
        debug {
            // Android runs debuggable apps slower, which delays the preview. Set to true to attach a debugger.
            isDebuggable = false
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Связь с часами через приложение Pebble от Core Devices
    implementation(libs.pebblekit2.client)
}
