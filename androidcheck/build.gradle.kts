// Type-checks the Android platform layer (no AndroidX) against Robolectric's android-all framework jar.
// Used only where Google Maven/Android SDK are unavailable. Not part of the app build.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
plugins { kotlin("jvm"); kotlin("plugin.serialization") }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
val app = "../app/src/main/java/studio/unwritten/app"
sourceSets["main"].kotlin.apply {
    srcDir("stubs")
    srcDir(app)
    include("androidx/**", "studio/unwritten/app/R.kt", "**/render/*.kt", "**/llm/*.kt", "**/tts/*.kt", "**/device/*.kt", "**/research/*.kt", "**/export/*.kt")
    include("render/*.kt", "llm/*.kt", "tts/*.kt", "device/*.kt", "research/*.kt", "export/*.kt")
}
// Optional: -PsherpaApi=<dir with sherpa-onnx's Tts.kt> also checks the Kokoro adapter (app/src/sherpa).
providers.gradleProperty("sherpaApi").orNull?.let { api ->
    sourceSets["main"].kotlin.srcDir(api)
    sourceSets["main"].kotlin.srcDir("../app/src/sherpa/java")
    sourceSets["main"].kotlin.include("com/k2fsa/**", "studio/unwritten/app/tts/*.kt", "tts/*.kt", "**/tts/SherpaTts.kt", "Tts.kt", "SherpaTts.kt")
}
dependencies {
    compileOnly(files(providers.gradleProperty("androidAll").get()))
    implementation(project(":core"))
}
