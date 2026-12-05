plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Auf GitHub (CI) immer denselben Debug-Schlüssel verwenden, damit sich jede neue
// Version über die alte installieren lässt (sonst erzeugt jeder Build einen neuen).
if (System.getenv("CI") == "true") {
    val debugKeystore = java.io.File(System.getProperty("user.home"), ".android/debug.keystore")
    debugKeystore.parentFile.mkdirs()
    debugKeystore.writeBytes(
        java.util.Base64.getMimeDecoder()
            .decode(rootProject.file("signing/debug.keystore.b64").readText())
    )
}

android {
    namespace = "de.nico.autovideo"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.nico.autovideo"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "2.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // Ganze Ordner durchsuchen
    implementation("androidx.documentfile:documentfile:1.0.1")
    // Video-Player + Mediensitzung
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    // Wie bei AA Browser eingebunden
    implementation("androidx.car.app:app:1.4.0")
}
