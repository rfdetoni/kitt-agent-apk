plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}
val kittAbi = providers.gradleProperty("kittAbi").orElse("arm64-v8a").get()
require(kittAbi in setOf("arm64-v8a", "x86_64")) { "Unsupported KITT ABI" }

android {
    namespace = "com.kitt.agent"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.kitt.agent"
        minSdk = 29
        targetSdk = 36
        versionCode = 16
        versionName = "0.6.3"
        ndk { abiFilters += kittAbi }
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
            install("kitt-agent-cli @ git+https://github.com/rfdetoni/kitt-agent-cli.git@fefa0ca4198b5b186c303bbed110757a5e631a9a")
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
