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
        versionCode = 11
        versionName = "0.5.1"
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
            install("kitt-agent-cli @ git+https://github.com/rfdetoni/kitt-agent-cli.git@3f2f4e29a13ff8faa79f46d79f9769942fff881e")
        }
        extractPackages("kitt")
    }
}
dependencies {
    implementation("com.nimbusds:nimbus-jose-jwt:10.9.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.1")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.compose.foundation:foundation:1.8.3")
    implementation("androidx.compose.ui:ui:1.8.3")
}
