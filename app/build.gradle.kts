import java.util.Properties

plugins { id("com.android.application") }

val distribution = Properties().apply {
    val config = rootProject.file(".signing/release.properties")
    if (config.isFile) config.reader().use { load(it) }
}

android {
    namespace = "net.ryuya_dev.galaxygamemonitor"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    buildFeatures { buildConfig = true }
    defaultConfig {
        applicationId = namespace
        minSdk = 36
        targetSdk = 37
        versionName = "0.4.56"
        versionCode = 69
        ndk {
            // 実機 Galaxy (64bit arm64-v8a) 専用のため不要 ABI を除外して APK を軽量化
            abiFilters += "arm64-v8a"
        }
    }
    androidResources {
        // 自アプリが提供する対応 10 ロケールのみ保持
        localeFilters += listOf("en", "ja", "ko", "zh-rCN", "zh-rTW", "ru", "pt-rBR", "in", "tr", "es")
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    signingConfigs {
        if (distribution.isNotEmpty()) {
            create("distribution") {
                storeFile = rootProject.file(distribution.getProperty("storeFile"))
                storePassword = distribution.getProperty("storePassword")
                keyAlias = distribution.getProperty("keyAlias")
                keyPassword = distribution.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("distribution")
            vcsInfo { include = false }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        jniLibs {
            // Xposed/Vector ロードおよび 16KiB アライメント維持のため非圧縮 STORED 配置を維持
            useLegacyPackaging = false
        }
        resources {
            // libxposed メタデータ (META-INF/xposed/**) と assets/** 以外の不要メタデータを除外
            excludes += listOf(
                "DebugProbesKt.bin",
                "kotlin/**",
                "META-INF/*.version",
                "META-INF/androidx/**",
                "META-INF/services/kotlinx.*",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/DEPENDENCIES",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/*.kotlin_module",
                "kotlin-tooling-metadata.json",
                "META-INF/com/android/build/gradle/app-metadata.properties",
            )
        }
    }
}

// ライセンス本文だけを変更した場合も検証を再実行する。
tasks.withType<Test>().configureEach {
    inputs.dir("src/main/assets/licenses")
}

dependencies {
    implementation("dev.ryuya.xposedkit:xposed-runtime-kit:0.2.2")
    implementation("org.luckypray:dexkit:2.3.1")
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    implementation("com.google.android.material:material:1.14.0")
    testImplementation("io.github.libxposed:api:102.0.0")
    testImplementation("junit:junit:4.13.2")
}
