plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.quest.capabilitylab.immersive"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.quest.capabilitylab.immersive"
        minSdk = 34
        targetSdk = 34
        versionCode = 4
        versionName = "0.4.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes.add("META-INF/LICENSE") }
}
dependencies {
    val sdk = "0.15.0"
    implementation("com.meta.spatial:meta-spatial-sdk:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-toolkit:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-vr:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-isdk:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-mruk:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-physics:$sdk")
    implementation("androidx.core:core-ktx:1.13.1")
}
