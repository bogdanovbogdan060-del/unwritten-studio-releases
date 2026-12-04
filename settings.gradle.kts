pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "unwritten-studio"

// Platform-independent production engine (pure Kotlin/JVM, unit-tested on any machine).
include(":core")
// Desktop/CI harness that runs the full pipeline with host tools (ffmpeg, espeak-ng) for verification.
include(":devharness")

// The Android application needs the Android SDK + Google Maven. It is included automatically
// when an SDK is configured (local.properties sdk.dir or ANDROID_HOME). Pass -Punwritten.jvmOnly=true to skip.
val hasSdk = file("local.properties").takeIf { it.exists() }?.readText()?.contains("sdk.dir") == true ||
    System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null
if (hasSdk && providers.gradleProperty("unwritten.jvmOnly").orNull != "true") {
    include(":app")
}

// Optional type-check of the Android platform layer against Robolectric's android-all jar (-PandroidAll=/path/android-all.jar)
if (providers.gradleProperty("androidAll").isPresent) { include(":androidcheck"); include(":uicheck") }
