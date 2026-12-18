import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.lumaia.streaming"
    compileSdk = 36
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    api(project(":core"))
    implementation(project(":camera"))
    // Maintained Android build of Google's libwebrtc (Apache-2.0 / BSD), from Maven Central.
    api("io.getstream:stream-webrtc-android:1.3.10")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}

dependencies { testImplementation("junit:junit:4.13.2") }
android { testOptions { unitTests.isReturnDefaultValues = true } }
