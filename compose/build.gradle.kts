plugins {
    id("com.android.application") version "9.5.0" apply false
    id("com.android.test") version "9.5.0" apply false
    id("androidx.baselineprofile") version "1.5.0" apply false
    id("io.gitlab.arturbosch.detekt") version "1.23.8" apply false
    // Built-in Kotlin (AGP 9+): do not apply org.jetbrains.kotlin.android.
    // Compose / serialization plugins pin KGP ≥2.2.10 for the whole build.
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.10" apply false
    id("com.google.devtools.ksp") version "2.3.16" apply false
    id("com.google.dagger.hilt.android") version "2.60.1" apply false
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0" apply false
}
