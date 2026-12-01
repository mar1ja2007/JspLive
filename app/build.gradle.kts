plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "mk.skopje.bus"
    compileSdk = 35

    defaultConfig {
        applicationId = "mk.skopje.bus"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
    }

    // Постојан клуч: секој нов APK се инсталира како ажурирање (поставките остануваат).
    signingConfigs {
        create("bus") {
            storeFile = file("bus-release.jks")
            storePassword = "skopjebus123"
            keyAlias = "bus"
            keyPassword = "skopjebus123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("bus")
        }
        debug {
            signingConfig = signingConfigs.getByName("bus")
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
        abortOnError = false
    }
}

// Без надворешни библиотеки – само Android SDK и Kotlin stdlib.
dependencies {}
