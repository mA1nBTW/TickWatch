import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// CI build number (GitHub Actions), so every build installs as an update over the previous one
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "0").toInt()

android {
    namespace = "ua.pavlenko.tickwatch"
    compileSdk = 35

    defaultConfig {
        applicationId = "ua.pavlenko.tickwatch"
        minSdk = 30          // Wear OS 3+
        targetSdk = 35
        versionCode = 100 + buildNumber
        versionName = "1.3.$buildNumber"
    }

    signingConfigs {
        // One fixed key for every build, so updates install over each other without
        // uninstalling (an uninstall would reset the settings). The key is public on purpose:
        // this is a sideloaded hobby app, not a Play Store release. If you fork the project
        // and distribute your own builds, replace it with your own keystore.
        create("tickwatch") {
            storeFile = file("tickwatch.keystore")
            storePassword = "tickwatch"
            keyAlias = "tickwatch"
            keyPassword = "tickwatch"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("tickwatch")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("tickwatch")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Settings screen: Compose for Wear OS
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.wear.compose:compose-material:1.4.0")
    implementation("androidx.wear.compose:compose-foundation:1.4.0")

    // Tile
    implementation("androidx.wear.tiles:tiles:1.4.0")
    implementation("androidx.wear.protolayout:protolayout:1.2.0")
    implementation("androidx.wear.protolayout:protolayout-material:1.2.0")
    implementation("androidx.concurrent:concurrent-futures:1.2.0")

    testImplementation("junit:junit:4.13.2")
}
