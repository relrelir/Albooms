buildscript {
    dependencies {
        // AGP 9 compiles Kotlin itself ("built-in Kotlin"). This pins the Kotlin version it uses,
        // so it matches the Compose compiler plugin below (both come from libs.versions.toml).
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.google.services) apply false
}
