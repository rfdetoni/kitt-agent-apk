plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}
android {
    namespace = "com.kitt.agent"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.kitt.agent"
        minSdk = 29
        targetSdk = 36
        versionCode = 8
        versionName = "0.1.7"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
chaquopy {
    defaultConfig {
        version = "3.14"
        pip {
            install("kitt-agent-cli @ git+https://github.com/rfdetoni/kitt-agent-cli.git@48375ed841c20c10eeec339647d3d11e217d9940")
        }
        extractPackages("kitt")
    }
}
dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.1")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.compose.foundation:foundation:1.8.3")
    implementation("androidx.compose.ui:ui:1.8.3")
}
