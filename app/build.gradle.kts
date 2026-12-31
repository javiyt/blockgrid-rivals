// Android application (docs/ARCHITECTURE.md): one Activity, Compose and Material 3.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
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
val campaignAssetsDir = layout.buildDirectory.dir("generated/campaignAssets")

val syncCampaignAsset = tasks.register<Copy>("syncCampaignAsset") {
    from(rootProject.file("content/campaign.json"))
    into(campaignAssetsDir)
}

android {
    namespace = "dev.javiyt.blockgridrivals"
    compileSdk = libs.versions.compileSdk.get().toInt()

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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = libs.versions.composeCompiler.get()
    }

    sourceSets {
        getByName("main") {
            // Generated copy of content/campaign.json (see syncCampaignAsset above).
            assets.srcDir(campaignAssetsDir)
        }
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
