// Plugins are put on the build classpath here (instead of per-module versions) so that the Android
// Gradle Plugin is only resolved when an Android SDK is configured. The pure-Kotlin modules
// (:core, :devharness) therefore build and test on any JDK machine without Google Maven access.
buildscript {
    val androidEnabled = rootProject.file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") } ||
        System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null
    repositories {
        if (androidEnabled) google()
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.1.0")
        classpath("org.jetbrains.kotlin:kotlin-serialization:2.1.0")
        classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.1.0")
        if (androidEnabled) {
            classpath("com.android.tools.build:gradle:8.7.3")
            classpath("com.google.devtools.ksp:symbol-processing-gradle-plugin:2.1.0-1.0.29")
        }
    }
}
