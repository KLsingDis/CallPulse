plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ktlint)
}

android {
    namespace = "com.example.callcounter"
    compileSdk = 34

    val appVersionCode = providers.gradleProperty("app.versionCode")
        .orElse("1")
        .get()
        .toInt()
    val appVersionName = providers.gradleProperty("app.versionName")
        .orElse("1.0.0")
        .get()
    val saasBaseUrl = providers.gradleProperty("callpulse.saasBaseUrl")
        .orElse(System.getenv("SAAS_BASE_URL") ?: "")
        .get()
    val saasApiKey = providers.gradleProperty("callpulse.saasApiKey")
        .orElse(System.getenv("SAAS_API_KEY") ?: "")
        .get()
    // Debug 构建禁止默认携带生产应用 key；需要联调时显式注入独立的调试 key。
    val debugSaasBaseUrl = providers.gradleProperty("callpulse.debugSaasBaseUrl")
        .orElse(System.getenv("SAAS_DEBUG_BASE_URL") ?: saasBaseUrl)
        .get()
    val debugSaasApiKey = providers.gradleProperty("callpulse.debugSaasApiKey")
        .orElse(System.getenv("SAAS_DEBUG_API_KEY") ?: "")
        .get()

    defaultConfig {
        applicationId = "com.example.callcounter"
        minSdk = 26
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "SAAS_BASE_URL", "\"${saasBaseUrl.escapeForBuildConfig()}\"")
        buildConfigField("String", "SAAS_API_KEY", "\"${saasApiKey.escapeForBuildConfig()}\"")
    }

    val releaseKeystoreFile = listOfNotNull(
        System.getenv("RELEASE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }?.let(::file),
        file("keystore/release.keystore"),
        file("${System.getProperty("user.home")}/.callpulse/release-callpulse.keystore")
    ).firstOrNull { it.isFile } ?: file("keystore/release.keystore")
    val releaseStorePassword = System.getenv("RELEASE_STORE_PASSWORD").orEmpty()
    val releaseKeyAlias = System.getenv("RELEASE_KEY_ALIAS").orEmpty()
    val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD").orEmpty()
    val hasUnifiedSigning = releaseKeystoreFile.isFile &&
        releaseStorePassword.isNotBlank() &&
        releaseKeyAlias.isNotBlank() &&
        releaseKeyPassword.isNotBlank()

    signingConfigs {
        create("release") {
            storeFile = releaseKeystoreFile
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
    }

    buildTypes {
        debug {
            buildConfigField("String", "SAAS_BASE_URL", "\"${debugSaasBaseUrl.escapeForBuildConfig()}\"")
            buildConfigField("String", "SAAS_API_KEY", "\"${debugSaasApiKey.escapeForBuildConfig()}\"")
            if (hasUnifiedSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

fun String.escapeForBuildConfig(): String =
    replace("\\", "\\\\").replace("\"", "\\\"")

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
}
