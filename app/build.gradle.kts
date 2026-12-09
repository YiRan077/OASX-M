import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/**
 * 发布签名配置。
 *
 * 为什么必须配：手机上的正式版是用 keys/oasxm-release.jks 签的，而 Android 要求
 * **覆盖安装时签名必须一致**（证书 SHA-256 相同），否则报
 * INSTALL_FAILED_UPDATE_INCOMPATIBLE。
 * 以前这里没配签名，构建出来的是 debug 签名包，装到手机上必然失败。
 *
 * 密钥路径和口令放在仓库外的 signing.properties（不进 git），
 * 找不到就返回 null，构建照常进行（只是没有发布签名，便于别人 clone 后编译）。
 */
val signingProps: Properties? = run {
    val f = rootProject.file("signing.properties")
    if (!f.exists()) null
    else Properties().apply { f.inputStream().use { load(it) } }
}

android {
    namespace = "com.yysauto"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.yysauto"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "1.5"
    }

    signingConfigs {
        if (signingProps != null) {
            create("release") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
                // v1/v2/v3 全签，跟已发布的 v1.0/v1.1 保持一致，
                // 避免旧系统装不上或覆盖安装校验失败。
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // debug 包也用它签名，这样 build/outputs 里无论哪个变体
            // 都能直接覆盖安装到已装正式版的手机上。
            if (signingProps != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingProps != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        viewBinding = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // 中文离线文字识别（内置模型，不依赖 GMS）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
}



