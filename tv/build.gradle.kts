// L'appli de la télé (Android TV / Google TV) : mêmes moteur (:core) et identité (:ui-common) que le téléphone,
// écrans pensés pour la télécommande. Même identifiant que l'appli du téléphone (même fiche Play, piste « Android TV »).
// Voir docs/architecture.md.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.rollandostudio.universaltvcast.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.rollandostudio.universaltvcast"
        minSdk = 26
        targetSdk = 36
        // Numéros à part de ceux du téléphone (même fiche Play : chaque version envoyée doit avoir le sien).
        versionCode = 100001
        versionName = "1.2.1-tv"
    }
    androidResources {
        localeFilters += listOf(
            "en", "fr", "es", "de", "it", "nl", "pt-rBR",
            "ja", "ko", "zh-rCN", "zh-rTW", "ru", "uk", "pl", "cs", "ar", "tr", "hi", "in", "sv", "ro", "vi", "th",
        )
    }
    val upload = System.getenv("UTC_UPLOAD_STORE_FILE")?.takeIf { project.findProperty("testUnlock") != "true" }
    signingConfigs {
        if (upload != null) create("upload") {
            storeFile = file(upload)
            storePassword = System.getenv("UTC_UPLOAD_STORE_PASSWORD")
            keyAlias = System.getenv("UTC_UPLOAD_KEY_ALIAS")
            keyPassword = System.getenv("UTC_UPLOAD_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (upload != null) "upload" else "debug")
        }
    }
    flavorDimensions += "store"
    productFlavors {
        create("play") { dimension = "store" }
        create("libre") { dimension = "store"; versionNameSuffix = "-libre" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core"))
    implementation(project(":ui-common"))
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.media3.ui)
    // Rangée « Continuer à regarder » des télés Android TV (Watch Next).
    implementation(libs.tvprovider)
    // QR codes (partager, signaler un problème : la télé n'a ni mail ni feuille de partage).
    implementation(libs.zxing.core)
    debugImplementation(libs.compose.ui.tooling)
}
