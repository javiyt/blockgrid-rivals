// Android application (docs/ARCHITECTURE.md): one Activity, Compose and Material 3.
// AGP 9.x provides built-in Kotlin support: no kotlin-android plugin is applied
// here (see developer.android.com/build/migrate-to-built-in-kotlin). The KGP
// version is aligned to 2.5.0 through the kotlin-compose plugin below.
plugins {
    alias(libs.plugins.android.application)
    // Compose Compiler ships with Kotlin since 2.0 (no kotlinCompilerExtensionVersion).
    alias(libs.plugins.kotlin.compose)
}

// T28 (docs/tasks/T28.md point 1): optional signing configuration for the beta variant.
// The keystore must exist outside Git (e.g., $HOME/.blockgrid/beta-test.jks).
// If keystore.properties is missing, assembleBeta produces an unsigned APK.
// Never commit keystore files or credentials (AC-3).
val keystorePropertiesFile = rootProject.file("keystore.properties")
val hasKeystoreProperties = keystorePropertiesFile.exists()

// T12 (docs/tasks/T12.md, point 1; docs/RULES.md «Included campaign»):
// only content/campaign.json is packaged as a game resource. The copy is
// a whitelist of a single file — never a srcDir of the whole content/
// folder — so solutions.json and validate_levels.py never enter the APK
// (AC-3). The generated directory feeds the main assets source set.
// NOTE: AGP 9's source-set API rejects Provider instances; unwrap the
// build directory to a plain File at configuration time (the build
// directory is a fixed value source, not a task output). The task
// dependency on syncCampaignAsset is wired manually below.
val campaignAssetsDir: File = layout.buildDirectory.dir("generated/campaignAssets").get().asFile

val syncCampaignAsset = tasks.register<Copy>("syncCampaignAsset") {
    from(rootProject.file("content/campaign.json"))
    into(campaignAssetsDir)
}

android {
    namespace = "dev.javiyt.blockgridrivals"
    // Compose BOM 2026.12.00 (Compose UI 1.13.1) requires compileSdk >= 37.1;
    // AGP 9's compileSdkMinor selects the minor platform (android-37.1).
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        applicationId = "dev.javiyt.blockgridrivals"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // T28: versionCode can be overridden via -Pblockgrid.versionCode for update testing
        versionCode = (project.findProperty("blockgrid.versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = "0.1.0-beta01"
        // Instrumented Compose tests (T09): the standard AndroidX runner.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // T27 (docs/tasks/T27.md point 1): the optimized build is
            // measured with a profileable optimized build, so the
            // release variant is profileable (android:profileable).
            // The flag changes no runtime behavior; T28 owns the
            // publication of the release APK.
            isProfileable = true
        }

        // T28 (docs/tasks/T28.md point 1): beta variant for local testing.
        // - applicationIdSuffix separates beta data space from debug
        // - versionName 0.1.0-beta01 identifies the private beta
        // - versionCode can be overridden via -Pblockgrid.versionCode for updates
        // - Conditional signing: uses keystore.properties if present, else unsigned
        create("beta") {
            isDebuggable = false
            isMinifyEnabled = false
            applicationIdSuffix = ".beta"

            // Conditional signing configuration (T28 AC-2: document pending if missing)
            if (hasKeystoreProperties) {
                // Load keystore properties manually (avoids java.util.Properties import issues in Kotlin DSL)
                val props = mutableMapOf<String, String>()
                keystorePropertiesFile.readLines().forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                        val parts = trimmed.split("=", limit = 2)
                        if (parts.size == 2) {
                            props[parts[0].trim()] = parts[1].trim()
                        }
                    }
                }
                
                signingConfigs {
                    create("beta") {
                        storeFile = file(props["storeFile"] ?: error("storeFile not found in keystore.properties"))
                        storePassword = props["storePassword"] ?: error("storePassword not found in keystore.properties")
                        keyAlias = props["keyAlias"] ?: error("keyAlias not found in keystore.properties")
                        keyPassword = props["keyPassword"] ?: error("keyPassword not found in keystore.properties")
                    }
                }
                signingConfig = signingConfigs.getByName("beta")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // T42 (docs/tasks/T42.md point 1): the Compose journeys run on the JVM
    // through Robolectric. isIncludeAndroidResources exposes the real
    // resources/assets to the sandbox; the nine --add-opens flags are the
    // exact list of the official Robolectric getting-started guide for
    // JDK 17+ (the project runs JDK 21). Test-only: the flags widen
    // reflection in the forked unit-test JVM, never in the app.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                    "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                )
            }
        }
    }

    buildFeatures {
        compose = true
    }

    sourceSets {
        getByName("main") {
            // Generated copy of content/campaign.json (see syncCampaignAsset above).
            // AGP 9 new DSL: use the `directories` mutable set (`srcDir` is deprecated).
            assets.directories += campaignAssetsDir.absolutePath
        }
    }
}

// Kotlin 2.x + AGP 9 built-in Kotlin: jvmTarget moved out of the deprecated
// android.kotlinOptions DSL (removed in KGP 2.5); compilerOptions is the
// supported replacement. With built-in Kotlin it defaults to
// compileOptions.targetCompatibility (17); set explicitly for clarity.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // :app → :engine (T01). The engine is pure Kotlin/JVM, without Android.
    implementation(project(":engine"))
    // :app → :duel (T32, docs/tasks/T32.md): the room UI consumes the duel
    // protocol (DuelSession) and the in-memory channel seam. T33 (#33) will
    // supply the LAN transport that feeds the same session; the protocol
    // module itself is never modified from here.
    implementation(project(":duel"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)

    // T17 (docs/tasks/T17.md): private persistence for the versioned save
    // document. Deliberately an :app dependency only; :engine stays pure
    // (AC-3, docs/ARCHITECTURE.md).
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // rememberSaveable for the transient view selection (T08).
    implementation(libs.androidx.compose.runtime.saveable)

    // GameViewModel and its compose integration (T08, docs/ARCHITECTURE.md).
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    debugImplementation(libs.androidx.compose.ui.tooling)

    // Instrumented Compose tests (T09, docs/tasks/T09.md point 3): the
    // BOM is declared here too because platform constraints of the main
    // implementation do not reach the androidTest configurations.
    // Test-only: they do not enter the release APK.
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // Unit tests of the ViewModel and the board geometry (T08).
    testImplementation(libs.junit)

    // T42 (docs/tasks/T42.md point 2): the Compose journeys run on the JVM
    // through Robolectric. Test-only — none of these enter the APK. The
    // BOM is declared here too because platform constraints of the main
    // implementation do not reach the test configurations (same reason as
    // the androidTest block above).
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
}

// The asset merge tasks must see the generated campaign.json: the copy
// runs before preBuild and before every merge*Assets task. Copy is
// incremental, so editing content/campaign.json re-triggers the merge.
tasks.named("preBuild") { dependsOn(syncCampaignAsset) }
tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("Assets")) {
        dependsOn(syncCampaignAsset)
    }
}

// ---------------------------------------------------------------------------
// Convenience task: compile the debug APK, boot an emulator if none is
// running, install the APK and launch the app. Intended for local manual
// testing only; it never runs in CI (scripts/check.sh does not invoke it).
//
// Usage:
//   ./gradlew :app:runOnEmulator              # boots the first usable AVD
//   ./gradlew :app:runOnEmulator -Pavd=Pixel_9
//
// "Usable" means the AVD definition exists AND its system image is
// installed in the SDK; broken AVDs (common after SDK cleanup) are
// skipped when choosing automatically.
//
// If an emulator (or a physical device) is already connected, the task
// installs onto it without booting anything new.
// ---------------------------------------------------------------------------
val runOnEmulator = tasks.register("runOnEmulator") {
    description = "Compiles the debug APK, boots an emulator if needed, installs and launches the app."
    group = "blockgrid"
    dependsOn("assembleDebug")

    doLast {
        // SDK location: ANDROID_HOME/ANDROID_SDK_ROOT first, then local.properties.
        fun localSdkDir(): String? =
            rootProject.file("local.properties").takeIf { it.exists() }?.readLines()
                ?.firstOrNull { it.startsWith("sdk.dir=") }
                ?.substringAfter("=")?.replace("\\:", ":")?.takeIf { it.isNotBlank() }
        val sdk = File(
            System.getenv("ANDROID_HOME")
                ?: System.getenv("ANDROID_SDK_ROOT")
                ?: localSdkDir()
                ?: error("No SDK found: set ANDROID_HOME or sdk.dir in local.properties")
        )
        val adb = File(sdk, "platform-tools/adb")
        val emulator = File(sdk, "emulator/emulator")
        require(adb.canExecute()) { "adb not found at $adb" }
        require(emulator.canExecute()) { "emulator not found at $emulator" }

        fun run(vararg args: String, check: Boolean = true): String {
            val proc = ProcessBuilder(*args).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            if (check && code != 0) error("Command failed (${code}): ${args.joinToString(" ")}\n$output")
            return output
        }

        fun emulatorSerials(): List<String> =
            run(adb.absolutePath, "devices").lines()
                .drop(1)
                .map { it.trim() }
                .filter { it.startsWith("emulator-") && it.substringAfter('\t').trim() == "device" }
                .map { it.substringBefore('\t').trim() }

        // Pick the AVD: -Pavd wins; otherwise the first (sorted) AVD whose
        // system image exists in the SDK.
        fun avdSystemImage(avdHome: File, avd: String): File? {
            val config = File(avdHome, "$avd.avd/config.ini")
            if (!config.exists()) return null
            val sysDir = config.readLines()
                .firstOrNull { it.trimStart().startsWith("image.sysdir.") }
                ?.substringAfter("=")?.trim() ?: return null
            return File(sdk, sysDir).takeIf { it.exists() }
        }

        val avdHome = File(
            System.getenv("ANDROID_AVD_HOME")
                ?: File(System.getProperty("user.home"), ".android/avd").absolutePath
        )
        val avdName = (project.findProperty("avd") as String?) ?: run {
            val usable = avdHome.listFiles()
                ?.filter { it.isDirectory && it.name.endsWith(".avd") }
                ?.map { it.name.removeSuffix(".avd") }
                ?.sorted()
                ?.filter { avdSystemImage(avdHome, it) != null }
                ?: emptyList()
            usable.firstOrNull()
                ?: error("No usable AVD in $avdHome (all system images missing?); create one with Android Studio or pass -Pavd=<name>")
        }
        if ((project.findProperty("avd") as String?) != null) {
            require(avdSystemImage(avdHome, avdName) != null) {
                "AVD '$avdName' has no system image installed in $sdk"
            }
        }
        logger.lifecycle("Using AVD '$avdName'.")

        // 1. Boot an emulator only if none is already running.
        var serial = emulatorSerials().firstOrNull()
        if (serial == null) {
            logger.lifecycle("No emulator running; booting AVD '$avdName'...")
            val logFile = layout.buildDirectory.file("emulator-$avdName.log").get().asFile
            val emulatorProcess = ProcessBuilder(
                emulator.absolutePath, "-avd", avdName,
                "-no-snapshot-save", "-no-boot-anim"
            ).redirectOutput(logFile).redirectErrorStream(true).start()

            // Poll for boot completion (max 5 minutes); fail fast if the
            // emulator process dies (broken AVD, missing image, ...).
            val deadline = System.currentTimeMillis() + 300_000
            var booted = false
            while (System.currentTimeMillis() < deadline) {
                if (!emulatorProcess.isAlive) {
                    error("Emulator exited before booting; see $logFile")
                }
                val boot = run(adb.absolutePath, "shell", "getprop", "sys.boot_completed", check = false).trim()
                if (boot == "1") {
                    booted = true
                    break
                }
                Thread.sleep(2_000)
            }
            if (!booted) {
                error("Emulator did not finish booting within 5 minutes; see $logFile")
            }
            serial = emulatorSerials().firstOrNull() ?: error("Emulator disappeared after boot; see $logFile")
            logger.lifecycle("Emulator ready: $serial")
        } else {
            logger.lifecycle("Using already-running emulator: $serial")
        }

        // 2. Install the debug APK just built.
        val apk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
        require(apk.exists()) { "APK not found at $apk; run :app:assembleDebug first" }
        logger.lifecycle("Installing ${apk.name} on $serial...")
        run(adb.absolutePath, "-s", serial, "install", "-r", apk.absolutePath)

        // 3. Launch the app.
        val appId = android.defaultConfig.applicationId
            ?: error("applicationId is not configured for :app")
        logger.lifecycle("Launching $appId...")
        run(
            adb.absolutePath, "-s", serial, "shell",
            "monkey", "-p", appId, "-c", "android.intent.category.LAUNCHER", "1"
        )
        logger.lifecycle("Done. The app is running on $serial (AVD '$avdName').")
    }
}

