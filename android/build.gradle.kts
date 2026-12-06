plugins {
    // Declaring the Compose compiler plugin at 2.5.0 also aligns AGP 9's built-in
    // Kotlin Gradle plugin to 2.5.0 (see AGP "migrate to built-in Kotlin" docs).
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
