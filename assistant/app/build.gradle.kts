plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.quest.assistant"
    compileSdk = 35
    androidResources { noCompress += "onnx" }
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    sourceSets.getByName("main").assets.srcDir(rootProject.layout.buildDirectory.dir("offline-speech/assets"))
    sourceSets.getByName("main").java.srcDir(rootProject.layout.buildDirectory.dir("wireless-adb/java"))
    sourceSets.getByName("main").assets.srcDir(rootProject.layout.buildDirectory.dir("wireless-adb/assets"))
    defaultConfig {
        applicationId = "dev.quest.assistant"
        minSdk = 34
        targetSdk = 34
        versionCode = 127
        versionName = "0.12.105"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release"); targets += listOf("questquiet", "questvoice", "spake2") } }
    }
    buildTypes {
        getByName("release") {
            // CI signs both APKs after assembly. Keep JNI and reflection entry points intact.
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes.addAll(listOf("META-INF/LICENSE","META-INF/NOTICE","META-INF/versions/9/OSGI-INF/MANIFEST.MF","META-INF/versions/9/module-info.class")) }
}
dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    val sdk = "0.15.0"
    implementation("com.meta.spatial:meta-spatial-sdk:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-toolkit:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-vr:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-isdk:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-mruk:$sdk")
    implementation("com.meta.spatial:meta-spatial-sdk-physics:$sdk")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.conscrypt:conscrypt-android:2.10.0")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.87")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
