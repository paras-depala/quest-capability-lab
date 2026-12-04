plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.quest.assistant"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    sourceSets.getByName("main").assets.srcDir(rootProject.layout.buildDirectory.dir("offline-speech/assets"))
    defaultConfig {
        applicationId = "dev.quest.assistant"
        minSdk = 34
        targetSdk = 34
        versionCode = 10
        versionName = "0.8.0"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release"); targets += "questquiet" } }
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
