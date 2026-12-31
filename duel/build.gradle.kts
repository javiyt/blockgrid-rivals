// Pure JVM duel module (docs/tasks/T29.md, docs/DUELS.md): shared
// challenge definition and victory rules for two participants. No
// Android, no Context, no I/O, no sockets (transport is T31+); it
// depends on :engine for the campaign content, the sessions and the
// T07 scoring, and never recomputes them.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":engine"))
    testImplementation(libs.junit)
}