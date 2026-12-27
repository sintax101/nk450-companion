import java.util.Properties

plugins { id("com.android.application") }

android {
    namespace = "com.nk450.companion"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nk450.companion"
        minSdk = 31
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.7.0"
        // From the GitHub secret MAPS_API_KEY, or secrets.properties on a computer. Never from the source code.
        val local = rootProject.file("secrets.properties")
        manifestPlaceholders["MAPS_API_KEY"] = System.getenv("MAPS_API_KEY")?.ifBlank { null }
            ?: (if (local.exists()) Properties().apply { local.inputStream().use { load(it) } }.getProperty("MAPS_API_KEY") else null) ?: "NO_KEY"
    }
    // Fixed key for test builds only, so each new APK installs over the last one.
    signingConfigs {
        create("test") {
            storeFile = file("test-signing.keystore")
            storePassword = "android"
            keyAlias = "nk450test"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("test") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.android.gms:play-services-maps:20.1.0")
    implementation("org.mapsforge:mapsforge-map-android:0.25.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
