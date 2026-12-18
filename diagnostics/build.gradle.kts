import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.lumaia.diagnostics"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.lumaia.diagnostics"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"
        if (providers.gradleProperty("lumaia.allAbis").orNull != "true") ndk { abiFilters += listOf("arm64-v8a") }
    }
    androidResources { localeFilters += listOf("hu", "en") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    buildTypes { release { isMinifyEnabled = false } }
    // One stable key for every build, so a new version installs over the old one (signing/README.md).
    signingConfigs.getByName("debug") {
        val ks = rootProject.file("signing/lumaia.keystore")
        if (ks.isFile) { storeFile = ks; storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android" }
    }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":gimbal"))
    implementation(project(":uikit"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
}
