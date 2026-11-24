plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.fieldnote"
    compileSdk = 36
    ndkVersion = "27.1.12297006"
    defaultConfig {
        applicationId = "dev.fieldnote"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += providers.gradleProperty("targetAbi").getOrElse("arm64-v8a") }
        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_STL=c++_shared", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON", "-DCMAKE_BUILD_TYPE=Release"); targets += "fieldnote" }
        }
        testInstrumentationRunner = "dev.fieldnote.DeviceCheck"
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    androidResources { noCompress += listOf("bin", "onnx") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0") }

val verifyModels = tasks.register("verifyModels") {
    doLast {
        check(file("src/main/assets/models/speech.bin").length() == 59_707_625L) {
            "Run tools/fetch-models.sh to install the pinned multilingual Whisper weights."
        }
        for (name in listOf("speech.bin", "encoder.onnx", "reader.onnx", "vocab.txt")) {
            check(file("src/main/assets/models/$name").isFile) {
                "Missing $name. Run tools/fetch-models.sh from the repository root."
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyModels) }
