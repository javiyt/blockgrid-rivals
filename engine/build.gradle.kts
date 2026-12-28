// Motor JVM puro (docs/ARQUITECTURA.md): sin Android, sin Context, sin E/S.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    testImplementation(libs.junit)
}
