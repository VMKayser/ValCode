plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.valcode.ide.rust"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    api("net.java.dev.jna:jna:5.14.0@aar")
}

val cargoBinDir = "${System.getProperty("user.home")}/.cargo/bin"
val basePath = System.getenv("PATH") ?: ""
val rustPath = "$cargoBinDir:$basePath"
val repoRoot = rootProject.file("..")
val jniLibsDir = project.file("src/main/jniLibs")
val generatedKotlinDir = project.file("src/main/kotlin")

val buildRustDebug by tasks.registering(Exec::class) {
    workingDir = repoRoot
    environment("PATH", rustPath)
    environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    commandLine(
        "$cargoBinDir/cargo",
        "ndk",
        "-t", "arm64-v8a",
        "-P", "28",
        "-o", jniLibsDir.absolutePath,
        "build",
        "-p", "uniffi-bridge"
    )
}

val generateUniFFIBindings by tasks.registering(Exec::class) {
    dependsOn(buildRustDebug)
    workingDir = repoRoot
    environment("PATH", rustPath)
    commandLine(
        "$cargoBinDir/cargo",
        "run",
        "-p", "uniffi-bindgen",
        "--",
        "generate",
        "${jniLibsDir.absolutePath}/arm64-v8a/libvalcode_core.so",
        "--language", "kotlin",
        "--no-format",
        "--out-dir", generatedKotlinDir.absolutePath
    )
}

tasks.named("preBuild") {
    dependsOn(generateUniFFIBindings)
}
