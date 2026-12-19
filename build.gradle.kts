// Root build file keeps task wiring minimal. Android/Gradle plugin tasks (including `build` and
// `lint`) are provided by included modules.
//
// AGP 9.x ships built-in Kotlin support (no `org.jetbrains.kotlin.android` plugin needed). On
// AGP 9.5 the bundled KGP defaults to 2.2.10; the classpath below pins the newer 2.5.0 compiler
// (allowed for AGP 9.0+ as long as KGP >= 2.2.10).
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
}
