import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 读取本地签名配置（android/keystore.properties，已 gitignore）
// 文件不存在时跳过 release 签名，debug / 未签名 release 仍可正常构建
val keystorePropsFile = rootProject.file("keystore.properties")
val hasKeystore = keystorePropsFile.exists()
val keystoreProps = Properties().apply {
    if (hasKeystore) {
        // 用 readText()（UTF-8）+ 去掉可能的 BOM：
        // Properties.load(InputStream) 按 ISO-8859-1 解析，BOM 会粘到第一个 key 上
        load(keystorePropsFile.readText().removePrefix("\uFEFF").reader())
    }
}

// UAPI（uapis.cn）密钥：android/uapi.properties（已 gitignore），键名 UAPI_KEY。
// 也可以不建这个文件 —— 应用内「设置 → 自定义背景」里直接填，存 SharedPreferences。
// 两种方式都不把密钥写进代码，也不拼进 URL（只放 Authorization 头）。
val uapiPropsFile = rootProject.file("uapi.properties")
val uapiKey: String = if (uapiPropsFile.exists()) {
    Properties().apply {
        load(uapiPropsFile.readText().removePrefix("\uFEFF").reader())
    }.getProperty("UAPI_KEY").orEmpty()
} else {
    ""
}

android {
    namespace = "com.tgzjdv.music"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.tgzjdv.music"
        minSdk = 24
        targetSdk = 35
        versionCode = 44
        versionName = "1.1.42"

        // 后端 API 地址（可通过 buildConfig 覆盖）
        buildConfigField("String", "API_BASE", "\"https://api.tgzjdv.cn/api\"")
        buildConfigField("String", "WEB_BASE", "\"https://music.tgzjdv.cn\"")
        // UAPI 密钥默认值（空 = 由应用内设置提供）。绝不硬编码真实密钥。
        buildConfigField("String", "UAPI_KEY", "\"$uapiKey\"")

        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // release 构建不再跑 lint（lintVitalAnalyzeRelease 单次就要 20 分钟左右，
    // 是构建慢的主因）。需要检查时手动执行 `gradlew :app:lintRelease`。
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.materialkolor)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)

    // 液态玻璃：真·背景模糊 + 透镜折射 + 通透 + 边缘高光（Apache-2.0）
    implementation(libs.backdrop)

    debugImplementation(libs.androidx.compose.ui.tooling)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
