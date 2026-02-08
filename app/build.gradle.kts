import java.util.Properties
import java.io.FileInputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.google.gms.google-services")
}

// Загрузка паролей из keystore.properties (если файл существует)
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    FileInputStream(keystorePropertiesFile).use { input ->
        keystoreProperties.load(input)
    }
}

android {
    namespace = "com.example.chonline"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.taonline.app"  // Уникальный ID для RuStore
        minSdk = 24
        targetSdk = 35
        versionCode = 7  // Увеличено для новой публикации
        versionName = "1.5"  // Обновлена версия

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17")
            }
        }
    }

    signingConfigs {
        create("release") {
            // Используем keystore файл если он существует
            val keystoreFile = rootProject.file("taonline-release-key.jks")
            if (keystoreFile.exists() && keystorePropertiesFile.exists()) {
                storeFile = keystoreFile
                storePassword = keystoreProperties["KEYSTORE_PASSWORD"] as String? ?: ""
                keyAlias = "taonline-key"
                keyPassword = keystoreProperties["KEY_PASSWORD"] as String? ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Используем подпись если keystore настроен
            if (keystorePropertiesFile.exists() && rootProject.file("taonline-release-key.jks").exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
    implementation("com.squareup.okhttp3:okhttp:4.9.3")
    implementation("io.coil-kt:coil-compose:2.2.2") // Для загрузки изображений
    implementation("androidx.activity:activity-compose:1.7.2") // Для Activity Result API
    implementation ("androidx.work:work-runtime-ktx:2.9.0")
    
    // CameraX для съемки панорам без сжатия и 360 панорам
    val cameraxVersion = "1.3.3"
    implementation("androidx.camera:camera-core:${cameraxVersion}")
    implementation("androidx.camera:camera-camera2:${cameraxVersion}")
    implementation("androidx.camera:camera-lifecycle:${cameraxVersion}")
    implementation("androidx.camera:camera-view:${cameraxVersion}")
    implementation("androidx.camera:camera-extensions:${cameraxVersion}")
    
    // OpenCV для качественной склейки панорам
    // Используем официальный OpenCV из Maven Central (начиная с версии 4.9.0)
    implementation(files("libs/opencv-4.9.0.aar"))

    // ExifInterface для корректной ориентации изображений
    implementation("androidx.exifinterface:exifinterface:1.3.6")
    
    // Firebase Cloud Messaging для push-уведомлений
    implementation(platform("com.google.firebase:firebase-bom:33.9.0"))
    implementation("com.google.firebase:firebase-messaging-ktx")
    implementation("com.google.firebase:firebase-analytics-ktx")

}