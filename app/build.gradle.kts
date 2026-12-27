plugins { id("com.android.application") }

android {
    namespace = "com.nk450.companion"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nk450.companion"
        minSdk = 31
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.6.0"
        // Stays false until Google has authorized its map on the motorcycle's dash in writing.
        // See docs/google-maps-tft.md. Nothing in the app can change it while running.
        buildConfigField("boolean", "GOOGLE_MAPS_TFT_AUTHORIZED", "false")
    }
    // The signing key is never in this repository. With a key, each new APK installs over the last one.
    // Without a key, Android's own debug key for this computer is used.
    val key = file("signing.keystore")
    if (key.exists()) {
        signingConfigs {
            create("own") {
                storeFile = key
                storePassword = System.getenv("SIGNING_PASSWORD")
                keyAlias = System.getenv("SIGNING_ALIAS")
                keyPassword = System.getenv("SIGNING_PASSWORD")
            }
        }
        buildTypes { debug { signingConfig = signingConfigs.getByName("own") } }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("org.mapsforge:mapsforge-map-android:0.25.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
