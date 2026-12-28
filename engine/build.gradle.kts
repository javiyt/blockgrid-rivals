// Pure JVM engine (docs/ARCHITECTURE.md): no Android, no Context, no I/O.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    testImplementation(libs.junit)
}
