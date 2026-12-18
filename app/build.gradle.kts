import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.lumaia.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.lumaia.remote"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"
        // The Galaxy S21 FE is arm64. Pass -Plumaia.allAbis=true for a universal APK (emulators, 32-bit phones).
        if (providers.gradleProperty("lumaia.allAbis").orNull != "true") ndk { abiFilters += listOf("arm64-v8a") }
    }
    androidResources {
        localeFilters += listOf("hu", "en")
        noCompress += "tflite"
    }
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
    packaging {
        resources {
            excludes += listOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties",
                "META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.kotlin_module", "META-INF/DEPENDENCIES")
        }
        jniLibs { useLegacyPackaging = false }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric renders the real Compose UI on the JVM (screenshots + layout checks, no emulator needed).
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "3g"
            it.systemProperty("robolectric.graphicsMode", "NATIVE")
            it.systemProperty("lumaia.shots", rootProject.layout.buildDirectory.dir("ui-shots").get().asFile.absolutePath)
        }
    }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// The OBS receiver is an optional module: build with -Plumaia.withObs=false to leave it out
// entirely. The app finds it by reflection, so nothing else changes.
val withObs = providers.gradleProperty("lumaia.withObs").orNull != "false"

dependencies {
    implementation(project(":core"))
    implementation(project(":remote"))
    if (withObs) runtimeOnly(project(":obs"))
    implementation(project(":camera"))
    implementation(project(":streaming"))
    implementation(project(":gimbal"))
    implementation(project(":tracking"))
    implementation(project(":uikit"))
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-service:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
}
