import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.github.triplet.play") version "3.11.0"
}

val keystorePropsFile = listOf(
    rootProject.file("keystore.properties"),
    rootProject.file("../../keystore.properties")
).firstOrNull { it.exists() }

val keystoreProps = Properties().apply {
    if (keystorePropsFile != null) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

val appVersionName = "0.2.1"

android {
    namespace = "fun.tapps.revlab"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "fun.tapps.revlab"
        minSdk = 26
        targetSdk = 35
        versionCode = 7
        versionName = appVersionName

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
            }
        }
    }

    flavorDimensions += "formFactor"
    productFlavors {
        create("mobile") {
            dimension = "formFactor"
            minSdk = 26
            versionCode = 7
        }
        create("automotive") {
            dimension = "formFactor"
            minSdk = 29
            versionCode = 10007
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        // Persistent dev/sideload keystore tracked in repo so local & CI builds always share one cert.
        create("devSideload") {
            storeFile = rootProject.file("dev-sideload.keystore")
            storePassword = "firingorder-dev"
            keyAlias = "dev-sideload"
            keyPassword = "firingorder-dev"
        }

        create("release") {
            val ksPath = System.getenv("ANDROID_KEYSTORE_PATH")
            val ksPass = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            val keyAliasEnv = System.getenv("ANDROID_KEY_ALIAS")
            val keyPass = System.getenv("ANDROID_KEY_PASSWORD")
            val hasSecretKeystore = !ksPath.isNullOrBlank() &&
                !ksPass.isNullOrBlank() &&
                !keyAliasEnv.isNullOrBlank() &&
                !keyPass.isNullOrBlank() &&
                file(ksPath).exists()

            val localStorePath = keystoreProps.getProperty("storeFile")?.trim()
            val localStoreFile = if (!localStorePath.isNullOrBlank() && keystorePropsFile != null) {
                val candidate = file(localStorePath)
                if (candidate.isAbsolute) candidate else keystorePropsFile.parentFile.resolve(localStorePath)
            } else {
                null
            }
            val hasLocalKeystore = localStoreFile != null &&
                localStoreFile.exists() &&
                !keystoreProps.getProperty("storePassword").isNullOrBlank() &&
                !keystoreProps.getProperty("keyAlias").isNullOrBlank() &&
                !keystoreProps.getProperty("keyPassword").isNullOrBlank()

            if (hasSecretKeystore) {
                storeFile = file(ksPath!!)
                storePassword = ksPass
                keyAlias = keyAliasEnv
                keyPassword = keyPass
            } else if (hasLocalKeystore) {
                storeFile = localStoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            } else {
                // Fall back to the persistent dev-sideload keystore (never ephemeral ~/.android/debug.keystore).
                storeFile = rootProject.file("dev-sideload.keystore")
                storePassword = "firingorder-dev"
                keyAlias = "dev-sideload"
                keyPassword = "firingorder-dev"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("devSideload")
        }
        release {
            isMinifyEnabled = false
            ndk {
                debugSymbolLevel = "FULL"
            }
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    playConfigs {
        register("automotiveRelease") {
            track.set(providers.gradleProperty("automotivePlayTrack").orElse("automotive:internal"))
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

play {
    val creds = listOfNotNull(
        rootProject.file("play-service-account.json"),
        rootProject.file("../../play-service-account.json"),
        System.getenv("PLAY_SERVICE_ACCOUNT_JSON")?.takeIf { it.isNotBlank() }?.let { file(it) }
    ).firstOrNull { it.exists() }
    enabled.set(creds != null)
    if (creds != null) {
        serviceAccountCredentials.set(creds)
    }
    defaultToAppBundles.set(true)
    releaseName.set(appVersionName)
    track.set(providers.gradleProperty("playTrack").orElse("alpha"))
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-extended")

    testImplementation("junit:junit:4.13.2")
}
