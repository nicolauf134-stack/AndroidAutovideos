import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Fester Signaturschlüssel, damit sich jede neue Version über die alte installieren lässt.
// Der Schlüssel steht als Text hier drin und wird beim Bauen geprüft.
val avKeyB64 = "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"
val avKeystore: File = layout.buildDirectory.file("signing/autovideo.jks").get().asFile
run {
    val bytes = Base64.getDecoder().decode(avKeyB64.filterNot { it.isWhitespace() })
    val ks = KeyStore.getInstance("JKS")
    ks.load(ByteArrayInputStream(bytes), "autovideo".toCharArray())
    requireNotNull(ks.getKey("autovideo", "autovideo".toCharArray())) { "Schluessel fehlt" }
    avKeystore.parentFile.mkdirs()
    avKeystore.writeBytes(bytes)
}

android {
    namespace = "de.nico.autovideo"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.nico.autovideo"
        minSdk = 26
        targetSdk = 35
        versionCode = 14
        versionName = "3.1"
    }

    signingConfigs {
        create("fixed") {
            storeFile = avKeystore
            storeType = "jks"
            storePassword = "autovideo"
            keyAlias = "autovideo"
            keyPassword = "autovideo"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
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
    // Webansicht wie normales Chrome (für TikTok-Login)
    implementation("androidx.webkit:webkit:1.12.1")
    // Ganze Ordner durchsuchen
    implementation("androidx.documentfile:documentfile:1.0.1")
    // Video-Player + Mediensitzung
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    // Wie bei AA Browser eingebunden
    implementation("androidx.car.app:app:1.4.0")
}
