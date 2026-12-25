plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.jmviewer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jmviewer"
        minSdk = 35
        targetSdk = 35
        versionCode = 1
        versionName = "2.1.12"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 同时打包 arm64（真机 HTP NPU）和 x86_64（模拟器 CPU 深度推理，模拟器进程为原生 x86_64）。
        ndk { abiFilters.addAll(listOf("arm64-v8a", "x86_64")) }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // ZipDepth 只使用 HTP V81（B3110 / XR2 Gen2），按 BiCoBiCo 排除其余后端库减小 APK 体积。
            excludes += "**/libQnnGpu.so"
            excludes += "**/libQnnDsp*.so"
            for (version in listOf(68, 69, 73, 75, 79, 85)) {
                excludes += "**/libQnnHtpV${version}*.so"
            }
        }
    }

    // VibeLab 由创作者平台统一签名：仓库内不配置 release 签名，也不引用任何 keystore。
    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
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
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.foundation)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    // 与 BiCoBiCo 对齐：ZipDepth ONNX Base + QNN HTP NPU（V81）+ CPU 回退。
    // arm64 使用带 QNN EP 接口的本地 ORT AAR；x86_64（模拟器）取官方 ORT 的 x86_64 so 合并进来（见下方 mergeX86Ort 任务）。
    implementation(files("libs/onnxruntime-zipdepth-1.30.0.aar"))
    implementation("com.qualcomm.qti:onnxruntime-android-qnn:2.9.0") {
        exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
    }
    implementation("com.qualcomm.qti:qnn-runtime:2.53.0")
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}

configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}
