plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Mismas ABI que compila :rust-bridge. Sin este filtro el APK incluía JNA para todas las
// arquitecturas y se instalaba en teléfonos donde el núcleo no existe, que cerraban al abrir.
val valcodeAbis = (providers.gradleProperty("valcode.abis").orNull ?: "arm64-v8a")
    .split(',').map(String::trim).filter(String::isNotEmpty)

android {
    namespace = "dev.valcode.ide"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.valcode.ide"
        minSdk = 28
        targetSdk = 35
        versionCode = 3
        versionName = "0.5.1"

        if (valcodeAbis.size == 1) {
            ndk { abiFilters += valcodeAbis }
        }
    }

    // Con varias ABI se genera un APK por arquitectura y uno universal.
    if (valcodeAbis.size > 1) {
        splits {
            abi {
                isEnable = true
                reset()
                include(*valcodeAbis.toTypedArray())
                isUniversalApk = true
            }
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // Las clases de Android que usan las pruebas no hacen nada, en vez de fallar.
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":rust-bridge"))

    implementation(platform("androidx.compose:compose-bom:2025.04.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("com.caverock:androidsvg-aar:1.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(":rust-bridge:buildTermuxAgent")
}
