// Android application (docs/ARCHITECTURE.md): one Activity, Compose and Material 3.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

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
        versionCode = 1
        versionName = "0.1.0"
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
