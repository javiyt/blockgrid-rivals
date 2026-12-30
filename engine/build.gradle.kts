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

// Opt-in balance sweep of T26 (docs/tasks/T26.md): the extensive 500-seed
// simulation runs outside the APK, from the test source set, and is invoked
// only by scripts/balance.sh. It is deliberately not wired to `test` nor to
// any aggregate task, so a push or PR never runs it (the issue's
// out-of-scope clause); the fast regression tests in the same source set
// cover the simulator at a small scale.
tasks.register<JavaExec>("balanceSimulation") {
    group = "verification"
    description = "T26 balance sweep: 500 Free seeds x 2 strategies + campaign levels. Opt-in only."
    mainClass.set("dev.javiyt.blockgridrivals.engine.balance.BalanceSimulationMainKt")
    classpath = sourceSets["test"].runtimeClasspath
}
