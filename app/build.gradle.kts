plugins {
    id("com.android.application")
}

android {
    namespace = "com.erizz.antigravity"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.erizz.antigravity"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:161.0.20261130185826")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.core:core:1.19.1")
}
