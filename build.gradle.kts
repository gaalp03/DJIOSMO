// Root build: plugin classpath is declared here so the Kotlin and Android plugins share one classloader.
buildscript {
    val jvmOnly = providers.gradleProperty("lumaia.jvmOnly").orNull == "true"
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        maven("https://repo1.maven.org/maven2/")
        google()
    }
    dependencies {
        val kotlinVersion = "2.2.21"
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
        classpath("org.jetbrains.kotlin:kotlin-serialization:$kotlinVersion")
        classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$kotlinVersion")
        if (!jvmOnly) {
            classpath("com.android.tools.build:gradle:8.13.2")
        }
    }
}

allprojects {
    group = "app.lumaia"
    version = "1.0.0"
}
