plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

android {
    namespace = "com.aura.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aura.app"
        minSdk = 26          // Android 8 and newer
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        ndk {
            // Phones are arm64; x86_64 is only for the emulator check and is left out of the release APK.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    // One fixed key, so every new build installs over the previous one and keeps your lines and recordings.
    signingConfigs {
        create("aura") {
            storeFile = file("aura.jks")
            storePassword = "aurakey"
            keyAlias = "aura"
            keyPassword = "aurakey"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("aura")
            resValue("string", "app_name", "Aura")
        }
        debug {
            // Separate test app for the CI emulator check; it can load sample data.
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("aura")
            resValue("string", "app_name", "Aura test")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.packaging.jniLibs.excludes.addAll(listOf("lib/x86_64/**", "**/x86_64/*.so", "lib/x86/**", "lib/armeabi-v7a/**"))
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.webkit:webkit:1.12.1")
    // Reads text from a photo, on the phone (bundled model, no internet).
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Offline AI voice engine (Kokoro). Downloaded by ci/fetch-voice.sh, checked against a fixed hash.
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))
}
