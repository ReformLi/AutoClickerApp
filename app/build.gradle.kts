plugins {
    alias(libs.plugins.android.application)
    // Compose 编译器：AGP 9 已内置 Kotlin，仅需额外应用 Compose 插件
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.hpu.autoclicker"
    // 用整数重载声明 compileSdk：新的 compileSdk { version = release(36) } 块语法会让 compileSdk
    // 变成 AndroidApiLevel 类型，IDE 的 Compose Live Edit 插件用 %d 格式化它时会抛
    // IllegalFormatConversionException（d != AndroidApiLevel）。本项目未用到 API 36.1 特有功能。
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hpu.autoclicker"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 语音唤醒（sherpa-onnx 预编译 jniLibs 自带 libonnxruntime + JNI，arm64 约 33MB）：
        // 只保留 arm64-v8a（现代 Android 手机全部覆盖）。
        // 如需兼容 32 位旧设备或 x86 模拟器调试，把对应 ABI 的 .so 放进 src/main/jniLibs
        // 并在此追加 "armeabi-v7a" / "x86_64"，每个 ABI 体积约 +30MB。
        ndk {
            abiFilters += "arm64-v8a"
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
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    // 开启 Compose（XML 布局已全部迁移为 Compose）
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    // Compose 入口（Activity 的 setContent）
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.constraintlayout)

    // ===== Compose UI 依赖（版本由 BOM 统一约束）=====
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    // 服务内 ComposeView 的宿主生命周期支持
    implementation(libs.androidx.lifecycle.runtime.ktx)
    // 语音唤醒（代点器可选功能）：sherpa-onnx 以本地 jniLibs + vendor 的 Kotlin API 接入，
    // 不需要额外 Gradle 依赖（其自带 ONNX Runtime，避免与 onnxruntime-android 双份共存）。

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}