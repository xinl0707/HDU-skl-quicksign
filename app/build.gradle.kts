plugins {
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.android.application")
}

android {
    buildFeatures { compose = true }
    namespace = "dev.xinl0707.quicksign"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.xinl0707.quicksign"
        minSdk = 26
        targetSdk = 37
        versionCode = 115
        versionName = "3.2.12"
    }

    buildTypes {
        release {
            // 自用：debug 签名直接出可安装包
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.foundation:foundation:1.10.3")
    implementation("top.yukonga.miuix.kmp:miuix:0.8.8")
}
