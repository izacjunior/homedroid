import java.util.Properties

plugins {
    id("com.android.application")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

/**
 * Release signing key: from keystore.properties (see keystore.properties.example; never
 * committed) or, in CI, from HOMEDROID_KEYSTORE* environment variables. Without either,
 * release builds use the debug key, which is fine for local testing but can't update an
 * install signed with the real key.
 */
val releaseKey: Map<String, String>? = run {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) {
        val p = Properties().apply { file.inputStream().use(::load) }
        p.stringPropertyNames().associateWith { p.getProperty(it) }
    } else {
        System.getenv("HOMEDROID_KEYSTORE")?.let { path ->
            mapOf(
                "storeFile" to path,
                "storePassword" to System.getenv("HOMEDROID_KEYSTORE_PASSWORD").orEmpty(),
                "keyAlias" to System.getenv("HOMEDROID_KEY_ALIAS").orEmpty(),
                "keyPassword" to System.getenv("HOMEDROID_KEY_PASSWORD").orEmpty(),
            )
        }
    }
}

android {
    namespace = "dev.homedroid"
    compileSdk = 36

    defaultConfig {
        // Diagnostic package is isolated so it installs alongside the production Homedroid app.
        val isUsbSafTest = providers.gradleProperty("usbSafTest").orNull == "true"
        val isStorageBridge = providers.gradleProperty("storageBridge").orNull == "true"
        val isSafStorageExperiment = providers.gradleProperty("safStorageExperiment").orNull == "true"
        applicationId = when {
            isStorageBridge -> "dev.homedroid.storagebridge"
            isSafStorageExperiment -> "dev.homedroid.safexperiment"
            isUsbSafTest -> "dev.homedroid.usbsafdiagnostic"
            else -> "dev.homedroid"
        }
        manifestPlaceholders["mainActivityEnabled"] = (!isUsbSafTest && !isStorageBridge).toString()
        manifestPlaceholders["usbSafDiagnosticEnabled"] = isUsbSafTest.toString()
        manifestPlaceholders["storageBridgeActivityEnabled"] = (isStorageBridge || isSafStorageExperiment).toString()
        minSdk = 26
        targetSdk = 36
        versionCode = when {
            isStorageBridge -> 23000
            isSafStorageExperiment -> 21120
            isUsbSafTest -> 22000
            else -> 21010
        }
        versionName = when {
            isStorageBridge -> "2.3.0"
            isSafStorageExperiment -> "2.1.2-saf-experiment"
            isUsbSafTest -> "2.2.0"
            else -> "2.1.1"
        }
        testInstrumentationRunner = "dev.homedroid.CameraHardwareTest"
    }

    signingConfigs {
        releaseKey?.let { key ->
            create("release") {
                storeFile = file(key.getValue("storeFile"))
                storePassword = key.getValue("storePassword")
                keyAlias = key.getValue("keyAlias")
                keyPassword = key.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/*.so"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
