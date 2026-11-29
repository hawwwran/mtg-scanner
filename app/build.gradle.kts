plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.hawwwran.mtgscanner"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hawwwran.mtgscanner"
        minSdk = 31
        targetSdk = 35
        versionCode = 3
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Personal app for arm64 phones; ML Kit's native libs for other ABIs would triple the APK.
        ndk { abiFilters += "arm64-v8a" }
        // Directory holding manifest.json + carddb.sqlite.gz from tools/carddb (static hosting).
        // Empty: no automatic image-database updates.
        buildConfigField("String", "CARDDB_URL", "\"\"")
        // The latest release's update.json (update/Updater.kt); empty: no update checks.
        buildConfigField("String", "UPDATE_URL", "\"\"")
    }

    signingConfigs {
        create("release") {
            // The release key stays out of git (docs/signing.md); its passwords come from
            // ~/.gradle/gradle.properties. The release script builds in a fresh clone, which has no
            // keystore, and points at the checkout's with -PMTG_KEYSTORE_FILE.
            val keystore = (project.findProperty("MTG_KEYSTORE_FILE") as? String)?.let { file(it) }
                ?: rootProject.file("keystore.jks")
            if (keystore.exists()) {
                storeFile = keystore
                storePassword = (project.findProperty("MTG_KEYSTORE_PASSWORD") as? String) ?: ""
                keyAlias = (project.findProperty("MTG_KEY_ALIAS") as? String) ?: "mtg-scanner"
                keyPassword = (project.findProperty("MTG_KEY_PASSWORD") as? String) ?: ""
            }
        }
    }

    buildTypes {
        // Another app next to the released one, signed with the computer's debug key: it can't
        // update the released app nor be updated by a release, so it doesn't look for them.
        debug {
            applicationIdSuffix = ".debug"
            resValue("string", "app_name", "MTG Scanner dev")
        }
        release {
            resValue("string", "app_name", "MTG Scanner")
            buildConfigField("String", "UPDATE_URL", "\"https://github.com/hawwwran/mtg-scanner/releases/latest/download/update.json\"")
            // Without the keystore (another computer) the APK comes out unsigned.
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    // The on-device recognition test reads the real photos straight from testdata/
    // (gitignored photos + committed expected.tsv), so no copies live in the repo.
    sourceSets["androidTest"].assets.srcDir("../testdata")
    // The image-hash database from tools/carddb/build_db.py (gitignored). Without it the app
    // builds fine and image matching stays off.
    sourceSets["main"].assets.srcDir("../tools/carddb/out/app-assets")

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/LICENSE*",
                "/META-INF/DEPENDENCIES",
            )
        }
        // Compressed inside the APK: stored as they are, the code and OpenCV's and ML Kit's
        // native libraries made it 123 MB, and the hwnhub channel publishes through a git push,
        // which GitHub refuses for a file over 100 MB. Compressed it is about half. The cost is
        // on the phone: Android unpacks them on install, so the app takes more storage there.
        dex { useLegacyPackaging = true }
        jniLibs { useLegacyPackaging = true }
    }
}

// Room writes each schema version here (committed), so a migration can be checked against
// the schema it must produce.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.opencv)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.svg)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
