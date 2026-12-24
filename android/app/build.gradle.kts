plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "nz.motomaps.app"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "nz.motomaps.app"
        minSdk = 26
        targetSdk = 36
        // CI sets these from the run number so each test build installs over the last one.
        versionCode = (System.getenv("MM_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("MM_VERSION_NAME") ?: "0.1-dev"

        // Public Firebase web settings, the same ones the website uses (config.js).
        buildConfigField("String", "FIREBASE_API_KEY", "\"AIzaSyA7rf7_vXaPBJnEhFIXVjygQTVLOVQl8Q4\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"motomaps-94f3d\"")
        buildConfigField("String", "FIREBASE_APP_ID", "\"1:262208250486:web:2d43a2a39768f7492cb557\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"262208250486-jmv6f5hqni3nucf0cgh1m3sfvbdl62vj.apps.googleusercontent.com\"")
        // Mapbox public token for the app (no URL restriction, so it works on phones).
        buildConfigField("String", "MAPBOX_TOKEN", "\"${(System.getenv("MAPBOX_TOKEN") ?: providers.gradleProperty("mapboxToken").orNull ?: "")}\"")
    }

    signingConfigs {
        // Test-only key, committed on purpose so every test build can update the last one.
        // A separate private key is needed before publishing on the Play Store.
        create("test") {
            storeFile = file("motomaps-test.jks")
            storePassword = "motomaps-test"
            keyAlias = "motomaps-test"
            keyPassword = "motomaps-test"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("test")
            // Test builds only: Simulate ride (a pretend ride along the route)
            buildConfigField("boolean", "SIMULATE", "true")
            // where "New version available" looks: the test release
            buildConfigField("String", "UPDATE_TAG", "\"android-test\"")
            // emulators (x86_64) and modern phones only, to keep the download smaller
            ndk { abiFilters += listOf("x86_64", "arm64-v8a") }
        }
        release {
            buildConfigField("boolean", "SIMULATE", "false")
            buildConfigField("String", "UPDATE_TAG", "\"android-live\"")
            // phones only (64-bit and older 32-bit ARM), to keep the download smaller
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("test")
        }
    }

    // compress the map engine's native libraries inside the app file: a much smaller download
    packaging { jniLibs { useLegacyPackaging = true } }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.1")
    // Firebase pulls in an old Fragment; the activity-result APIs need 1.3+
    implementation("androidx.fragment:fragment-ktx:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")

    implementation("com.mapbox.maps:android-ndk27:11.37.1")
    // On-phone routing for detours with no signal. Valhalla 3.9.2 inside; the NZ tiles are
    // built with the same version by .github/workflows/nz-routing.yml.
    implementation("io.github.rallista:valhalla-mobile:0.6.6")
    implementation("io.github.rallista:valhalla-models-config:0.6.0")

    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")

    testImplementation("junit:junit:4.13.2")
}
