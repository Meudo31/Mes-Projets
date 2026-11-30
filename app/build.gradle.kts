plugins {
    id("com.android.application")
}

android {
    namespace = "fr.meudo.mesprojets"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.meudo.mesprojets"
        minSdk = 26
        // 34 et pas 35 : les écrans Java des projets ne gèrent pas l'affichage « bord à bord » imposé par Android 15
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        // Téléphones ARM seulement (la reconnaissance de texte de l'Indicateur Maps pèse ~11 Mo par architecture)
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // Clé de test fixe : chaque APK compilé par GitHub s'installe par-dessus le précédent, sans désinstaller.
    // Ce n'est pas une clé de publication (mot de passe « android », comme toute clé de débogage).
    signingConfigs {
        getByName("debug") {
            storeFile = file("cle-de-test.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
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

    packaging {
        resources.excludes += listOf("META-INF/*.kotlin_module", "META-INF/AL2.0", "META-INF/LGPL2.1")
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    // Tous les projets de projets/ sont inclus automatiquement
    rootDir.resolve("projets").listFiles()
        ?.filter { it.resolve("build.gradle.kts").exists() }
        ?.sortedBy { it.name }
        ?.forEach { implementation(project(":${it.name}")) }
}
