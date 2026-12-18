import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.lumaia.tracking"
    compileSdk = 36
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Models are memory-mapped by TFLite; they must stay uncompressed inside the APK.
    androidResources { noCompress += "tflite" }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    api(project(":core"))
    // On-device detection (Apache-2.0). Models in src/main/assets come from Google's public MediaPipe model bucket.
    implementation("com.google.mediapipe:tasks-vision:0.10.21")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
