plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.labelscan"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.labelscan"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"
    }

    flavorDimensions += "detector"
    productFlavors {
        create("locator") {
            dimension = "detector"
            applicationId = "com.example.labelscan"
            versionNameSuffix = "-locator"
            manifestPlaceholders["scanLabel"] = "铭牌 A 定框"
            buildConfigField("boolean", "USE_OPENCV", "false")
        }
        create("cv") {
            dimension = "detector"
            applicationId = "com.example.labelscan.cv"
            versionNameSuffix = "-cv"
            manifestPlaceholders["scanLabel"] = "铭牌 B 找边"
            buildConfigField("boolean", "USE_OPENCV", "true")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        noCompress += listOf("onnx", "txt")
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    val cameraVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraVersion")
    implementation("androidx.camera:camera-camera2:$cameraVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraVersion")
    implementation("androidx.camera:camera-view:$cameraVersion")

    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.19.2")

    // OpenCV 只在 cv flavor 里引入
    add("cvImplementation", "org.opencv:opencv:4.10.0")
}