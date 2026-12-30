plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "io.github.dirak44.duplicatechecker"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.dirak44.duplicatechecker"
        minSdk = 30
        targetSdk = 37
        // GitHub zählt mit jedem Bau hoch. Nur eine höhere Nummer lässt sich als Update installieren.
        versionCode = System.getenv("VERSION_CODE")?.toInt() ?: 1
        versionName = "0.2.0"
    }

    // Der Schlüssel liegt nie im Repo. Ohne ihn entsteht eine unsignierte Release-Version.
    val keystore = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "duplicatechecker"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        debug {
            // Eigene App-ID: Die Testversion läuft neben der echten App.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    // Bietet die Sprachen der App auch in den Android-Einstellungen an.
    androidResources {
        generateLocaleConfig = true
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
