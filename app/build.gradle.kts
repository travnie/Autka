import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.roborazzi)
}

// Release signing is opt-in: the CI release job exports these env vars after decoding a
// keystore from Actions secrets. When they're absent (local builds, debug CI, forks),
// no signing config is wired up and `assembleRelease` produces an UNSIGNED APK — which is
// fine for F-Droid (it signs its own builds) but not directly installable / not for Play.
// Nothing here ever embeds a key in the repo.
val releaseKeystorePath: String? = System.getenv("AUTKA_KEYSTORE")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.autka"
    compileSdk = 37
    // Compose 1.13.0 AARs require compiling against at least android-37.1.
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.autka"
        manifestPlaceholders["appAuthRedirectScheme"] = requireNotNull(applicationId)
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "0.0.3"
        // 64-bit only: MapLibre's 32-bit libmaplibre.so copies are 4 KB-aligned and
        // account for ~23 MB of the universal APK. The 64-bit copies are 16 KB-aligned,
        // which is what Play's 16 KB page-size requirement (from 2027-02-01) checks.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // Override per environment. 10.0.2.2 = host loopback from the Android emulator,
        // so `wrangler dev` (localhost:8787) is reachable in debug builds.
        buildConfigField("String", "BACKEND_BASE_URL", "\"http://10.0.2.2:8787/\"")
        buildConfigField("boolean", "ENABLE_MOCK_SOURCE", "true")
    }

    signingConfigs {
        if (releaseKeystorePath != null) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = System.getenv("AUTKA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("AUTKA_KEY_ALIAS")
                keyPassword = System.getenv("AUTKA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Verified live: GET / returns 200 and /offers, /import-services serve JSON.
            buildConfigField("String", "BACKEND_BASE_URL", "\"https://cargate.travny.workers.dev/\"")
            // Sample listings are useful in debug builds, but must never be mixed into
            // a production catalogue or presented as real marketplace data.
            buildConfigField("boolean", "ENABLE_MOCK_SOURCE", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Only sign when a keystore was provided; otherwise leave unsigned.
            if (releaseKeystorePath != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Robolectric (JVM screenshots) needs merged resources on the unit-test classpath.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

// AGP 9 removed the android.kotlinOptions DSL; Kotlin compiler options now live in the
// Kotlin Gradle plugin's top-level kotlin {} block.
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

// Hilt 2.59.2's aggregating javac step (hiltJavaCompileDebug) reads Kotlin class metadata
// via org.jetbrains.kotlin:kotlin-metadata-jvm, whose bundled version only parses up to
// metadata 2.3.0. Kotlin 2.4.0 emits metadata 2.4.0, so Hilt fails to read the classes.
// The reader sits on the (non-shaded) classpath, so force it to match the Kotlin version.
// The force tracks the catalog Kotlin version; remove it only once the Hilt
// release in use bundles a kotlin-metadata-jvm at least as new as that Kotlin version.
configurations.configureEach {
    resolutionStrategy {
        force("org.jetbrains.kotlin:kotlin-metadata-jvm:${libs.versions.kotlin.get()}")
    }
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.retrofit.core)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp.logging)
    implementation(libs.appauth)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.maplibre.android)
    implementation(libs.maplibre.annotations)

    implementation(libs.androidx.datastore.preferences)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    // JVM screenshots (Roborazzi on Robolectric): `./gradlew :app:recordRoborazziDebug`
    // writes PNGs to app/build/outputs/roborazzi without an emulator.
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.test.manifest)
}

// 16 KB page-size guard: fail CI if a dependency bump ships a 64-bit .so that is
// not 16 KB-aligned (or a 32-bit ABI sneaks back in past abiFilters). Wired as a
// finalizer of the assemble/bundle tasks instead of a workflow step, so Android
// CI (assembleDebug) and the release workflow (assembleRelease + bundleRelease)
// both run it with no workflow changes. CI-only: local and F-Droid builds do not
// need python3 on PATH. The script scans build/outputs, so it checks exactly the
// artifacts the preceding task produced; stale artifacts from earlier local
// builds are not a concern on a fresh CI checkout.
val verify16KbNativeAlignment by tasks.registering(Exec::class) {
    group = "verification"
    description = "Fails if packaged 64-bit native libraries are not 16 KB-aligned."
    commandLine(
        "python3",
        layout.projectDirectory.file("scripts/check_16kb_alignment.py").asFile.absolutePath,
        layout.buildDirectory.dir("outputs").get().asFile.absolutePath,
    )
}

if (System.getenv("CI") != null) {
    // matching + configureEach stays lazy and tolerates AGP registering the
    // assemble/bundle tasks after this script is evaluated; tasks.named()
    // here fails configuration because those tasks do not exist yet.
    tasks
        .matching { it.name in setOf("assembleDebug", "assembleRelease", "bundleRelease") }
        .configureEach { finalizedBy(verify16KbNativeAlignment) }
}
