// Type-checks the whole Android app module (UI included) using Compose Multiplatform desktop artifacts
// (same androidx.compose API) + Robolectric android-all + small stubs for AndroidX libraries that are
// only published on Google Maven. Verification aid only; the real build is :app.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
plugins { kotlin("jvm"); kotlin("plugin.serialization"); id("org.jetbrains.kotlin.plugin.compose") }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17); freeCompilerArgs.add("-Xsuppress-version-warnings") } }
sourceSets["main"].kotlin.srcDirs("stubs", "../app/src/main/java")
dependencies {
    compileOnly(files(providers.gradleProperty("androidAll").get()))
    // Real Filament class jars (from the AARs) when available: -PfilamentJars=dir
    providers.gradleProperty("filamentJars").orNull?.let { d -> compileOnly(fileTree(d) { include("*.jar") }) }
    implementation(project(":core"))
    implementation("org.jetbrains.compose.runtime:runtime-desktop:1.7.3")
    implementation("org.jetbrains.compose.ui:ui-desktop:1.7.3")
    implementation("org.jetbrains.compose.foundation:foundation-desktop:1.7.3")
    implementation("org.jetbrains.compose.material3:material3-desktop:1.7.3")
    implementation("org.jetbrains.compose.material:material-icons-extended-desktop:1.7.3")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose-desktop:2.8.4")
    implementation("org.jetbrains.androidx.navigation:navigation-compose-desktop:2.8.0-alpha10")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
}
// androidx support libraries (annotation, collection, lifecycle-common) are only on Google Maven; they are
// implementation details of Compose Desktop and not referenced by the app's own code.
configurations.all {
    exclude(group = "androidx.annotation"); exclude(group = "androidx.collection"); exclude(group = "androidx.lifecycle"); exclude(group = "androidx.arch.core")
    exclude(group = "androidx.savedstate"); exclude(group = "androidx.core"); exclude(group = "androidx.navigation")
}

// Generate the stub R/BuildConfig from the app's real resources so the check never goes stale.
val genR = tasks.register("generateStubR") {
    val strings = file("../app/src/main/res/values/strings.xml")
    val fonts = file("../app/src/main/res/font")
    val out = layout.buildDirectory.file("genR/studio/unwritten/app/R.kt")
    inputs.file(strings); inputs.dir(fonts); outputs.file(out)
    doLast {
        val names = Regex("<string name=\"([^\"]+)\"").findAll(strings.readText()).map { it.groupValues[1] }.toList()
        val fontNames = fonts.listFiles()!!.map { it.nameWithoutExtension }.sorted()
        val f = out.get().asFile; f.parentFile.mkdirs()
        f.writeText("package studio.unwritten.app\nobject R {\n  object string {\n" +
            names.mapIndexed { i, n -> "    const val $n = ${1000 + i}" }.joinToString("\n") +
            "\n  }\n  object font {\n" + fontNames.mapIndexed { i, n -> "    const val $n = ${i + 1}" }.joinToString("\n") +
            "\n  }\n}\nobject BuildConfig { const val SHERPA_ENABLED = false }\n")
    }
}
sourceSets["main"].kotlin.srcDir(layout.buildDirectory.dir("genR"))
tasks.named("compileKotlin") { dependsOn(genR) }
