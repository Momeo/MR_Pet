plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}


android {
    namespace = "com.dreamin.pico.mrpetdog"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.dreamin.pico.mrpetdog"
        minSdk = 30
        targetSdk = 35
        versionCode = 3
        versionName = "1.0.2"
        ndk { abiFilters.add("arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }
    buildFeatures { compose = true }

}

dependencies {
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.core)
    implementation(libs.spatial.sense)
    implementation(libs.spatial.tracking)
}
// 空间 SDK 提供被 PICO 适配的 Compose UI，与标准 UI 使用相同类名。
configurations.configureEach {
    exclude("androidx.compose.ui", "ui")
    exclude("androidx.compose.ui", "ui-graphics")
    exclude("androidx.compose.ui", "ui-text")
    exclude("androidx.compose.foundation", "foundation")
}
