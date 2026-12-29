plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
apply(from = rootProject.file("gradle/downloads.gradle.kts"))

// -PwithBetterTranslation=true adds the llama.cpp part for the optional
// translation model. It compiles C++ code and therefore needs the Android NDK.
val withBetterTranslation = (findProperty("withBetterTranslation") as String?).toBoolean()

android {
    namespace = "de.thailive.translator"
    compileSdk = 34

    defaultConfig {
        applicationId = "de.thailive.translator"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "1.5"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        if (withBetterTranslation) {
            externalNativeBuild { cmake {
                abiFilters("arm64-v8a")
                targets("better_translation")
                arguments("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static")
            } }
        }
    }

    signingConfigs {
        // The same test key for every build, so an update keeps the downloaded packs.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    if (withBetterTranslation) {
        externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    }

    sourceSets.getByName("main").assets.srcDir(project.extra["thaiAssets"] as File)
    androidResources { noCompress += "onnx" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false }
}

dependencies {
    implementation(files(project.extra["sherpaAar"] as File))
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.android.gms:play-services-tasks:18.2.0")
    testImplementation("junit:junit:4.13.2")
}

tasks.named("preBuild") { dependsOn("downloadSherpa", "downloadThaiModel") }
