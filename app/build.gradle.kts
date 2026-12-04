plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// Optional Kokoro/Piper TTS through sherpa-onnx: run scripts/fetch_sherpa_onnx.sh, then build with -Punwritten.sherpa=true
val sherpaEnabled = providers.gradleProperty("unwritten.sherpa").orNull == "true" && file("libs/sherpa-onnx/kotlin").exists()

android {
    namespace = "studio.unwritten.app"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "studio.unwritten.app"
        minSdk = 29
        targetSdk = 35
        // Rising version code so every CI build installs as an update over the previous one.
        // UNWRITTEN_BUILD_NUMBER (public build mirror) keeps versions above those built by the original repository.
        val run = (System.getenv("UNWRITTEN_BUILD_NUMBER") ?: System.getenv("GITHUB_RUN_NUMBER"))?.toIntOrNull() ?: 0
        versionCode = 100 + run
        versionName = "0.3.$run"
        // Phones are arm64. Emulator test builds add x86_64 with -Punwritten.abis=x86_64,arm64-v8a.
        ndk { abiFilters += (providers.gradleProperty("unwritten.abis").orNull?.split(',')?.map { it.trim() } ?: listOf("arm64-v8a")) }
        externalNativeBuild { cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_shared") } }
        buildConfigField("boolean", "SHERPA_ENABLED", sherpaEnabled.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    // One stable signing key for every build, so updates install over the existing app (Android rejects an
    // update signed with a different key). The key comes from CI secrets (see docs/SIGNING.md); without them the
    // build falls back to the per-machine debug key and prints a warning.
    val ksPath = System.getenv("UNWRITTEN_KEYSTORE")?.takeIf { it.isNotBlank() && file(it).exists() }
    signingConfigs {
        if (ksPath != null) create("stable") {
            storeFile = file(ksPath)
            storePassword = System.getenv("UNWRITTEN_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("UNWRITTEN_KEY_ALIAS")
            keyPassword = System.getenv("UNWRITTEN_KEY_PASSWORD")
        }
    }
    val appSigning = if (ksPath != null) signingConfigs.getByName("stable") else {
        logger.warn("WARNING: UNWRITTEN_KEYSTORE not set - APK signed with this machine's debug key; it cannot update an app signed with another key.")
        signingConfigs.getByName("debug")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = appSigning
        }
        debug { applicationIdSuffix = ".dev"; signingConfig = appSigning }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets["main"].java.srcDirs(if (sherpaEnabled) listOf("src/main/java", "src/sherpa/java", "libs/sherpa-onnx/kotlin") else listOf("src/main/java"))
    if (sherpaEnabled) sourceSets["main"].jniLibs.srcDirs("libs/sherpa-onnx/jniLibs")
    packaging { jniLibs { useLegacyPackaging = false } }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":core"))

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.apache.commons:commons-compress:1.27.1") // tar.bz2 voice packages (sherpa-onnx releases)
    // Interactive 3D viewer for imported glTF/GLB/VRM characters (local rendering, Apache-2.0)
    implementation("com.google.android.filament:filament-android:1.56.0")
    implementation("com.google.android.filament:gltfio-android:1.56.0")
    implementation("com.google.android.filament:filament-utils-android:1.56.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation(kotlin("test"))
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
