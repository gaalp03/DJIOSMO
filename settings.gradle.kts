// Lumaia Remote – multi-module build.
//
// Modules are deliberately decoupled:
//   :core       pure Kotlin – protocol, models, motion engine, DUML codec, tracking math
//   :remote     pure Kotlin – embedded HTTP/WebSocket server, pairing, controller arbitration, web UI assets
//   :obs        pure Kotlin – OPTIONAL clean OBS receiver module (remove it and everything else still works)
//   :camera     Android     – Camera2 engine, recorder, audio engine, device status
//   :streaming  Android     – WebRTC engine (low latency video/audio to browsers)
//   :gimbal     Android     – BLE gimbal drivers + diagnostics
//   :tracking   Android     – on-device person/face detection (MediaPipe)
//   :uikit      Android     – shared Compose theme and controls
//   :app        Android app – Lumaia Remote
//   :diagnostics Android app – standalone gimbal BLE diagnostic APK
//
// `-Plumaia.jvmOnly=true` builds only the pure Kotlin modules (no Android SDK needed).

pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        maven("https://repo1.maven.org/maven2/")
        google()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        maven("https://repo1.maven.org/maven2/")
    }
}

rootProject.name = "LumaiaRemote"

val jvmOnly = providers.gradleProperty("lumaia.jvmOnly").orNull == "true"

include(":core", ":remote", ":obs")
if (!jvmOnly) {
    include(":uikit", ":camera", ":streaming", ":gimbal", ":tracking", ":app", ":diagnostics")
}
