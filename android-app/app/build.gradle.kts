import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.duo.remote"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.duo.remote"
        minSdk = 26
        targetSdk = 35
        versionCode = 126
        versionName = "6.11.45"

        val localProps = Properties().apply {
            val f = rootProject.file("local.properties")
            if (f.exists()) f.inputStream().use { load(it) }
        }
        val tgApiId = localProps.getProperty("telegram.api_id")?.trim()?.toIntOrNull() ?: 32443170
        val tgApiHash = (localProps.getProperty("telegram.api_hash")?.trim()?.ifBlank { "29378c8e00cae3e4e3b6b13eed7c97cc" } ?: "29378c8e00cae3e4e3b6b13eed7c97cc")
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        buildConfigField("int", "TELEGRAM_API_ID", tgApiId.toString())
        buildConfigField("String", "TELEGRAM_API_HASH", "\"$tgApiHash\"")

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        buildConfig = true
    }
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs", "src/main/freerdpJniLibs")
        }
    }
    packaging {
        jniLibs {
            // Ensure bundled libaapt2.so & FreeRDP 3.x native libs extract cleanly with +x
            useLegacyPackaging = true
            pickFirsts += listOf("**/libc++_shared.so", "**/libcrypto.so", "**/libssl.so")
        }
    }
    androidResources {
        // Keep bundled Intro MP4 uncompressed so openRawResourceFd() maps zero-copy with instant seek & zero CPU inflate lag
        noCompress += listOf("mp4")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.github.tdlibx:td:1.8.56")
    implementation("com.android.tools.build:apksig:8.7.3")
    implementation(files("libs/duo_bonding.aar"))
    testImplementation("junit:junit:4.13.2")
}
