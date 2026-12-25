plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "ru.miacomsoft.cv60"

    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "ru.miacomsoft.myapplication"
        minSdk = 23
        targetSdk = 28
        versionCode = 200000
        versionName = "2.0.0-java"
    }

    signingConfigs {
        create("projectDebugKey") {
            storeFile = rootProject.file("tools/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("projectDebugKey")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("projectDebugKey")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // No external libraries: the app only uses Android framework APIs.
}
