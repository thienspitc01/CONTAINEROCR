plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.cont.ocr"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.cont.ocr"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        // Chỉ giữ ARM (Samsung Galaxy Tab) để APK nhỏ gọn
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Ký bằng debug key để cài được ngay (nội bộ). Muốn phát hành thì thay keystore riêng.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = false }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // Model OCR đóng gói sẵn trong APK -> chạy offline hoàn toàn
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
