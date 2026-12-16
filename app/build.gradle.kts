plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.sky.android"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sky.android"
        minSdk = 30
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // The signing key lives in a GitHub secret, never in the repository.
    val keystorePath = System.getenv("SKY_KEYSTORE_PATH")
    val keystorePass = System.getenv("SKY_KEYSTORE_PASSWORD")
    signingConfigs {
        if (keystorePath != null && keystorePass != null) {
            create("sky") {
                storeFile = file(keystorePath)
                storePassword = keystorePass
                keyAlias = "sky"
                keyPassword = keystorePass
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = if (keystorePath != null && keystorePass != null)
                signingConfigs.getByName("sky") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // Offline speech recognition for the "Sky" wake word
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}
