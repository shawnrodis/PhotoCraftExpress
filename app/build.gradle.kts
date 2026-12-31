plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.shawnrodis.photocraftexpress"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.shawnrodis.photocraftexpress"
        minSdk = 26
        targetSdk = 35
        // versionCode scheme from v0.2.11: base*10 + ABI offset
        // (universal +0, arm64 split +1) so a split install can
        // always upgrade to the next universal and vice versa.
        versionCode = 140
        versionName = "0.2.11"

        // ML Kit ships native libraries for four ABIs. The app ships to
        // physical phones/tablets only, so x86/x86_64 (emulator-only,
        // roughly half the native weight) are filtered out — same call
        // as the Toolbox app. Nothing else in the app needs them.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // Release signing (2026-12-15): one dedicated key, supplied by CI
    // through environment variables (GitHub secrets), so every build
    // carries the same signature and updates install over each other.
    // Local/debug builds without the env vars are unaffected.
    val releaseKeystoreFile = System.getenv("ANDROID_KEYSTORE_FILE")
    signingConfigs {
        create("release") {
            if (releaseKeystoreFile != null) {
                storeFile = file(releaseKeystoreFile)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "photocraft"
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    // ABI split (v0.2.11): arm64 phones download a split without
    // the armeabi-v7a ML Kit libraries (~21 MB smaller). The
    // universal APK is still built and published under the exact
    // name older updaters expect, so v0.2.10 installs update
    // normally; v0.2.11+ updaters prefer the split on arm64.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            if (releaseKeystoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            // R8 shrink + obfuscate, plus unused-resource removal.
            // Keep rules for ML Kit's JNI surface live in
            // proguard-rules.pro; the app code itself uses no
            // reflection or name-based serialization (org.json with
            // manual keys), so it needs no keeps.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        buildConfig = true
    }
    testOptions {
        // Unit tests touch Android stubs (e.g. Log via ExifInterface);
        // return defaults instead of throwing "not mocked".
        unitTests.isReturnDefaultValues = true
        // Screenshot rendering (ScreenshotTest, Robolectric) needs
        // the merged resources; harmless for the plain unit tests.
        unitTests.isIncludeAndroidResources = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/kotlin-project-structure-metadata.json"
            // Kotlin multiplatform metadata duplicated between lifecycle-common
            // and annotation jars (both ship the same androidx knm/manifest files).
            // These are Kotlin/Native compiler metadata, never read at Android
            // runtime, so dropping the whole trees from the APK is safe.
            excludes += "nonJvmMain/**"
            excludes += "commonMain/**"
            excludes += "**/*.knm"
        }
    }
}

// androidx.collection:collection-ktx was folded into androidx.collection:collection
// in 1.4.0, but an older transitive dep still pulls collection-ktx 1.2.0, whose
// classes duplicate collection 1.4.0's. Excluding the old module is safe:
// everything it provided now lives in collection itself.
configurations.all {
    exclude(group = "androidx.collection", module = "collection-ktx")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.2")

    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // EXIF orientation for photo loading (same version as the Toolbox app).
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    // System print UI for the export sheet's Print action.
    implementation("androidx.print:print:1.0.0")

    // On-device ML Kit (bundled models, no Play Services dependency):
    // face detection for Face / Makeup / Eyes, selfie segmentation for
    // Background (people-only in v0.2.0).
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")

    // Delta updates: bzip2 streams inside BSDIFF40 patches.
    // R8 shrinks this to the bzip2 classes actually used.
    implementation("org.apache.commons:commons-compress:1.26.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    // README screenshots: Robolectric native graphics renders the
    // real Compose surfaces on the JVM (no emulator, no phone), so
    // tools/screenshots.sh can regenerate assets/screenshots/.
    // Test-only; nothing here ships in the APK.
    testImplementation("org.robolectric:robolectric:4.14")
    testImplementation(platform("androidx.compose:compose-bom:2024.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    // Real org.json for unit tests (the Android stub jar throws).
    testImplementation("org.json:json:20240303")
}

// Arm64 split gets versionCode 141 (see scheme above).
@Suppress("DEPRECATION")
android.applicationVariants.all {
    outputs.all {
        val abi = filters.find { it.filterType == "ABI" }?.identifier
        if (abi == "arm64-v8a") {
            (this as com.android.build.gradle.internal.api.ApkVariantOutputImpl)
                .versionCodeOverride = 141
        }
    }
}

// Screenshot generation is opt-in (tools/screenshots.sh passes
// -PphotocraftScreenshots=true); a plain unit-test run skips it.
tasks.withType<Test>().configureEach {
    systemProperty(
        "photocraft.screenshots",
        providers.gradleProperty("photocraftScreenshots").orElse("false").get()
    )
    systemProperty(
        "photocraft.screenshotDir",
        providers.gradleProperty("photocraftScreenshotDir")
            .orElse(layout.buildDirectory.dir("screenshots").get().asFile.absolutePath)
            .get()
    )
}
