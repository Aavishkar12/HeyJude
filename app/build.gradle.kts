import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Optional: put gemini.apiKey=... in local.properties (never committed).
// The key can also be typed into the app's settings, which overrides this.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val geminiKey: String = localProps.getProperty("gemini.apiKey") ?: ""
val geminiModel: String = localProps.getProperty("gemini.model") ?: "gemini-flash-lite-latest"

android {
    namespace = "com.personal.assistant"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.personal.assistant"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "GEMINI_API_KEY", "\"$geminiKey\"")
        buildConfigField("String", "GEMINI_MODEL", "\"$geminiModel\"")
        // The phone is 64-bit ARM; skipping other CPU types keeps the APK smaller.
        ndk { abiFilters += "arm64-v8a" }
    }
    androidResources {
        noCompress += "onnx"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the local debug key so it installs straight from the build, no keystore needed.
            // Use this build day to day: Compose animations run much smoother than in a debug build.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.02.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // On-phone wake word, voice lock and speech detection (github.com/k2-fsa/sherpa-onnx)
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))
}
