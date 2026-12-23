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
// Una carpeta por variante: con una sola, el núcleo de depuración que necesitan los enlaces
// de Kotlin pisaba al optimizado y terminaba dentro del APK de release.
val debugJniLibsDir = project.file("src/debug/jniLibs")
val releaseJniLibsDir = project.file("src/release/jniLibs")
val generatedKotlinDir = project.file("src/main/kotlin")

// ABI que se compilan. Por defecto solo ARM64, para no alargar el ciclo de desarrollo:
//   ./gradlew :app:assembleDebug -Pvalcode.abis=arm64-v8a,armeabi-v7a,x86_64
val rustTargets = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "armeabi-v7a" to "armv7-linux-androideabi",
    "x86_64" to "x86_64-linux-android",
)
val valcodeAbis = (providers.gradleProperty("valcode.abis").orNull ?: "arm64-v8a")
    .split(',').map(String::trim).filter(String::isNotEmpty)
    .onEach { require(it in rustTargets) { "ABI no soportada: $it (opciones: ${rustTargets.keys})" } }
require(valcodeAbis.isNotEmpty()) { "valcode.abis está vacío" }
val ndkTargetArgs = valcodeAbis.flatMap { listOf("-t", it) }

val buildRustDebug by tasks.registering(Exec::class) {
    workingDir = repoRoot
    environment("PATH", rustPath)
    environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    commandLine(
        listOf("$cargoBinDir/cargo", "ndk") + ndkTargetArgs +
            listOf("-P", "28", "-o", debugJniLibsDir.absolutePath, "build", "-p", "uniffi-bridge"),
    )
}

val buildRustRelease by tasks.registering(Exec::class) {
    workingDir = repoRoot
    environment("PATH", rustPath)
    environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    commandLine(
        listOf("$cargoBinDir/cargo", "ndk") + ndkTargetArgs +
            listOf("-P", "28", "-o", releaseJniLibsDir.absolutePath, "build", "-p", "uniffi-bridge", "--release"),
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
        // Los enlaces de Kotlin son iguales en todas las ABI: basta leer una biblioteca.
        "${debugJniLibsDir.absolutePath}/${valcodeAbis.first()}/libvalcode_core.so",
        "--language", "kotlin",
        "--no-format",
        "--out-dir", generatedKotlinDir.absolutePath
    )
}

val agentAssetsDir = rootProject.file("app/src/main/assets/bin")

val buildTermuxAgent by tasks.registering(Exec::class) {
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
    inputs.property("abis", valcodeAbis)
    outputs.dir(agentAssetsDir)
    commandLine(
        listOf("$cargoBinDir/cargo", "ndk") + ndkTargetArgs +
            listOf("-P", "28", "build", "-p", "termux-agent", "--release"),
    )
    doLast {
        // La carpeta es solo de esta tarea: se rehace para no empaquetar agentes de otras ABI.
        agentAssetsDir.deleteRecursively()
        valcodeAbis.forEach { abi ->
            val built = File(repoRoot, "target/${rustTargets.getValue(abi)}/release/valcode-agent")
            require(built.exists()) { "Binario valcode-agent no encontrado en ${built.absolutePath}" }
            val asset = File(agentAssetsDir, "$abi/valcode-agent")
            asset.parentFile.mkdirs()
            built.copyTo(asset, overwrite = true)
            asset.setExecutable(true, false)
        }
    }
}

tasks.named("preBuild") {
    dependsOn(generateUniFFIBindings)
    dependsOn(buildTermuxAgent)
}

tasks.matching { it.name == "mergeDebugJniLibFolders" }.configureEach { dependsOn(buildRustDebug) }
tasks.matching { it.name == "mergeReleaseJniLibFolders" }.configureEach { dependsOn(buildRustRelease) }
