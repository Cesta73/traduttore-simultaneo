import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Libreria open source per il riconoscimento vocale (sherpa-onnx, licenza Apache 2.0).
// Viene scaricata alla prima compilazione e controllata con la sua impronta SHA-256.
val sherpaFile = file("libs/sherpa-onnx-2.0.4.aar")
val sherpaUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/" +
    "sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
val sherpaSha = "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"

fun sha256(f: File): String = MessageDigest.getInstance("SHA-256")
    .digest(f.readBytes()).joinToString("") { "%02x".format(it) }

if (!sherpaFile.exists() || sha256(sherpaFile) != sherpaSha) {
    sherpaFile.parentFile.mkdirs()
    logger.lifecycle("Scarico sherpa-onnx (circa 42 MB)...")
    URI(sherpaUrl).toURL().openStream().use { i -> sherpaFile.outputStream().use { i.copyTo(it) } }
    check(sha256(sherpaFile) == sherpaSha) { "sherpa-onnx: impronta SHA-256 non valida" }
}

android {
    namespace = "app.traduttore.simultaneo"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.traduttore.simultaneo"
        minSdk = 29 // Android 10: il minimo per catturare l'audio delle altre app
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    // Per aggiornare l'app senza disinstallarla serve sempre la stessa firma.
    // Se la variabile KEYSTORE_FILE esiste (vedi build.yml) si usa quella chiave.
    signingConfigs.getByName("debug") {
        System.getenv("KEYSTORE_FILE")?.let { storeFile = file(it) }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { viewBinding = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(files(sherpaFile))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
