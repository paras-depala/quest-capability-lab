plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.quest.assistant"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.quest.assistant"
        minSdk = 34
        targetSdk = 34
        versionCode = 8
        versionName = "0.7.1"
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
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
