import java.util.Properties

plugins {
    id("com.android.application")
}

// Liegt absichtlich außerhalb des Repos. Fehlt sie, entsteht ein unsigniertes APK.
val signingFile = rootProject.file("../ard-sounds-android-schluessel/signatur.properties")

android {
    namespace = "io.github.noobsquirr3l.hoerstuebchen"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.noobsquirr3l.hoerstuebchen"
        minSdk = 26
        targetSdk = 36
        versionCode = 3        // für jede neue Fassung erhöhen, sonst lehnt das Handy sie ab
        versionName = "1.2"
    }
    if (signingFile.exists()) {
        val details = Properties().apply { signingFile.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = signingFile.resolveSibling(details.getProperty("datei"))
            storePassword = details.getProperty("passwort")
            keyAlias = details.getProperty("name")
            keyPassword = details.getProperty("passwort")
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation("androidx.activity:activity:1.12.4")
    implementation("androidx.core:core:1.18.0")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-datasource:1.11.2")
    implementation("androidx.media3:media3-database:1.11.2")
    implementation("androidx.media3:media3-session:1.11.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
