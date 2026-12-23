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

val buildRustRelease by tasks.registering(Exec::class) {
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
        "-p", "uniffi-bridge",
        "--release"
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

val agentAssetOut = rootProject.file("app/src/main/assets/bin/valcode-agent")

val buildTermuxAgentArm64 by tasks.registering(Exec::class) {
    workingDir = repoRoot
    environment("PATH", rustPath)
    environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    // Sin entradas declaradas Gradle daba la tarea por "al día" mientras existiera el asset,
    // y el APK empaquetaba un valcode-agent viejo tras cambiar su código o el protocolo.
    inputs.files(
        fileTree(repoRoot) {
            include(
                "Cargo.toml",
                "Cargo.lock",
                "rust-toolchain.toml",
                "rust/crates/termux-agent/**",
                "rust/crates/core-protocol/**",
            )
            exclude("**/target/**")
        },
    )
    outputs.file(agentAssetOut)
    commandLine(
        "$cargoBinDir/cargo",
        "ndk",
        "-t", "arm64-v8a",
        "-P", "28",
        "build",
        "-p", "termux-agent",
        "--release"
    )
    doLast {
        val built = File(repoRoot, "target/aarch64-linux-android/release/valcode-agent")
        require(built.exists()) { "Binario valcode-agent no encontrado en ${built.absolutePath}" }
        agentAssetOut.parentFile.mkdirs()
        built.copyTo(agentAssetOut, overwrite = true)
        agentAssetOut.setExecutable(true, false)
    }
}

tasks.named("preBuild") {
    dependsOn(generateUniFFIBindings)
    dependsOn(buildTermuxAgentArm64)
}
