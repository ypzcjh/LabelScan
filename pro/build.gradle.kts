plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
}
android {
    namespace = "com.example.labelscan.pro"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.labelscan.pro.dual"
        ndk { abiFilters += "arm64-v8a" }
        minSdk = 26
        targetSdk = 34
        versionCode = 353
        versionName = "3.5.3"
    }
    val keyPath=System.getenv("LABELSCAN_KEYSTORE")
    val stableKey=!keyPath.isNullOrBlank() && listOf("LABELSCAN_STORE_PASSWORD","LABELSCAN_KEY_ALIAS","LABELSCAN_KEY_PASSWORD").all {!System.getenv(it).isNullOrBlank()}
    signingConfigs {
        if(stableKey) create("stable") {
            storeFile=file(keyPath!!)
            storePassword=System.getenv("LABELSCAN_STORE_PASSWORD")
            keyAlias=System.getenv("LABELSCAN_KEY_ALIAS")
            keyPassword=System.getenv("LABELSCAN_KEY_PASSWORD")
        }
    }
    buildTypes {
        getByName("debug") { if(stableKey) signingConfig=signingConfigs.getByName("stable") }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("org.opencv:opencv:4.10.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.19.2")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    for (lib in listOf("core", "camera2", "lifecycle", "view")) {
        implementation("androidx.camera:camera-$lib:1.3.4")
    }
    testImplementation("junit:junit:4.13.2")
}
