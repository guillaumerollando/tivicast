plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.rollandostudio.universaltvcast"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.rollandostudio.universaltvcast"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        // Version de test (-PtestUnlock) : l'heure de construction en plus, visible dans les réglages (« À propos »),
        // pour savoir sur le téléphone quelle version on essaie.
        versionName = "1.1.1" + if (project.findProperty("testUnlock") == "true")
            "-test-" + String.format("%1\$td.%1\$tm-%1\$tHh%1\$tM", System.currentTimeMillis()) else ""
    }

    packaging {
        resources {
            // Fichiers de BouncyCastle (venu avec la bibliothèque SMB) dont l'appli ne se sert pas : chiffrement
            // post-quantique et messages de vérification de certificats. Le code, lui, reste (R8 garde l'utile).
            excludes += listOf("org/bouncycastle/pqc/**", "org/bouncycastle/x509/*.properties", "org/bouncycastle/i18n/**")
        }
    }

    androidResources {
        // Choix de la langue de l'appli dans les réglages d'Android (13 et plus).
        generateLocaleConfig = true
        // Langues de l'appli (les traductions des bibliothèques dans d'autres langues sont écartées : APK plus léger).
        localeFilters += listOf(
            "en", "fr", "es", "de", "it", "nl", "pt-rBR",
            "ja", "ko", "zh-rCN", "zh-rTW", "ru", "uk", "pl", "cs", "ar", "tr", "hi", "in", "sv", "ro", "vi", "th",
        )
    }

    // Clé d'envoi Google Play (hors du dépôt : ~/Dev/Utils/keystore/universal-tv-cast-upload.{jks,env}) : prise si
    // l'environnement la donne (`source …/universal-tv-cast-upload.env`), sauf pour les versions de test du téléphone
    // de Guillaume (-PtestUnlock), qui restent sur la clé de debug pour s'installer par-dessus les précédentes.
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (upload != null) "upload" else "debug")
        }
    }
    // Deux versions tirées du même code :
    //  - « play » : la version publiée, avec Google Cast (bibliothèque de Google, non libre) en plus du DLNA ;
    //  - « libre » : sans aucune bibliothèque non libre (pour F-Droid) ; DLNA seul, Google Cast absent.
    flavorDimensions += "store"
    productFlavors {
        // Lien envoyé par « Partager l'appli » : la fiche du store d'où vient cette version.
        create("play") {
            dimension = "store"
            buildConfigField("String", "SHARE_URL", "\"https://play.google.com/store/apps/details?id=com.rollandostudio.universaltvcast\"")
        }
        create("libre") {
            dimension = "store"
            versionNameSuffix = "-libre"
            buildConfigField("String", "SHARE_URL", "\"https://github.com/guillaumerollando/universal-tv-cast\"")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Tests d'interface Compose sur la JVM (Robolectric) : gestes du doigt simulés, sans émulateur.
        unitTests.isIncludeAndroidResources = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin { jvmToolchain(17) }

// Classes du moteur déclarées stables pour Compose (immuables) : voir le fichier.
composeCompiler { stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf")) }

dependencies {
    // Le moteur (sources, réseau, envoi vers la télé…), commun avec l'appli de la télé.
    implementation(project(":core"))
    // Thème commun ; donne aussi Compose (BOM, ui, material3, icônes, lifecycle-runtime-compose) en « api ».
    implementation(project(":ui-common"))
    implementation(libs.activity.compose)
    implementation(libs.haze) // flou derrière la barre d’onglets
    implementation(libs.androidx.webkit)
    // Avis sur le Play Store, sans quitter l'appli (version Play).
    "playImplementation"(libs.play.review.ktx)
    // Pas utilisé directement : force une version récente de Fragment, que des bibliothèques tirent dans une version
    // trop ancienne pour les « ActivityResult » (vérification lint InvalidFragmentVersionForActivityResult).
    implementation(libs.fragment.ktx)
    implementation(libs.media3.ui)
    // Téléchargement « plus léger » : le film converti sur le téléphone (720p), par la puce vidéo.
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
