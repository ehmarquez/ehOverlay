plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ehmarquez.ehoverlay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ehmarquez.ehoverlay"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "1.9.2"
    }

    buildTypes {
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
