// Root build: applies the plugins from the version catalog without configuring them.
// Note: no kotlin-android plugin — AGP 9.x compiles Kotlin natively (built-in
// Kotlin); the KGP version comes from kotlin-jvm / kotlin-compose (2.5.0).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
