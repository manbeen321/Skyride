plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.skyride.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.skyride.app"
        minSdk = 30
        targetSdk = 34
        versionCode = 310
        versionName = "3.1.0"
    }

    signingConfigs {
        create("skyrideRelease") {
            val ks = System.getenv("SKYRIDE_KEYSTORE")
            if (!ks.isNullOrBlank() && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("SKYRIDE_KEYSTORE_PASS") ?: "skyride123"
                keyAlias = System.getenv("SKYRIDE_KEY_ALIAS") ?: "skyride"
                keyPassword = System.getenv("SKYRIDE_KEY_PASS") ?: "skyride123"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val ks = System.getenv("SKYRIDE_KEYSTORE")
            signingConfig = if (!ks.isNullOrBlank() && file(ks).exists()) {
                signingConfigs.getByName("skyrideRelease")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
