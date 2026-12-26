// A separate app: Android stops the app it starts this way, and that must not be Pact.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.pact.recorder"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.pact.recorder"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }
    buildTypes {
        // Signed like Pact's debug build, which its permission needs, but nothing can attach to it.
        debug { isDebuggable = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":recording"))
}
