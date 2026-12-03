plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.offerjudge"
    compileSdk = 34
    // 声の部品（ogg）は圧縮せずに入れる（MediaPlayer が assets から直接読むため）
    androidResources { noCompress += "ogg" }
    defaultConfig {
        applicationId = "com.example.offerjudge"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }
    // 毎回同じ鍵で署名して、上書きインストールできるようにする（デバッグ用の鍵なので公開してよい）
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    testImplementation("junit:junit:4.13.2")
}
