import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    api(project(":core"))
    api("io.ktor:ktor-server-core:3.1.3")
    implementation("io.ktor:ktor-server-cio:3.1.3")
    implementation("io.ktor:ktor-server-websockets:3.1.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.2.21")
    // Only for the UI dev server (loaded by reflection); the production server never depends on OBS.
    testRuntimeOnly(project(":obs"))
}

// Development server for UI work and browser tests: ./gradlew -Plumaia.jvmOnly=true :remote:devServer
tasks.register<JavaExec>("devServer") {
    group = "application"
    description = "Runs the web server with a stand-in backend (no camera) for UI development."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.lumaia.server.DevServerKt")
    args = listOfNotNull(project.findProperty("devPort")?.toString() ?: "8099", if (project.hasProperty("demo")) "--demo" else null,
        if (project.findProperty("demo")?.toString() == "calibrating") "--demo-calibrating" else null,
        if (project.findProperty("demo")?.toString() == "noback") "--demo-noback" else null)
}
