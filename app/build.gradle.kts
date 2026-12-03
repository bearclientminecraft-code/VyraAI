import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vyra.eyetransfer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vyra.eyetransfer"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Phones only (ARM). Drops the ~21 MB x86 MediaPipe library that only emulators need.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Compress native libraries inside the APK (smaller download; extracted on install).
        jniLibs.useLegacyPackaging = true
    }
    // The MediaPipe model is read straight from the APK, so it must be stored uncompressed.
    androidResources { noCompress += "task" }
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/models"))
}

// ---------------------------------------------------------------------------------------------
// MediaPipe Face Landmarker model (Apache-2.0, ~3.7 MB). Not committed to the repository: it is
// downloaded once into build/generated/models and packaged as an asset. If the download is
// impossible (offline), copy face_landmarker.task to app/build/generated/models/ by hand.
// ---------------------------------------------------------------------------------------------
val faceModelUrl =
    "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task"
val faceModelFile = layout.buildDirectory.file("generated/models/face_landmarker.task")

val downloadFaceLandmarkerModel by tasks.registering {
    val target = faceModelFile
    val url = faceModelUrl
    outputs.file(target)
    outputs.upToDateWhen { target.get().asFile.let { it.isFile && it.length() > 1_000_000L } }
    doLast {
        val file = target.get().asFile
        file.parentFile.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        try {
            val connection = URI(url).toURL().openConnection()
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            connection.getInputStream().use { input -> part.outputStream().use { input.copyTo(it) } }
            check(part.length() > 1_000_000L) { "Downloaded model is too small (${part.length()} bytes)" }
            check(part.renameTo(file)) { "Could not move the model into place" }
        } catch (e: Exception) {
            part.delete()
            throw GradleException(
                "Could not download the Face Landmarker model from $url (${e.message}). " +
                    "Download it manually and place it at ${file.absolutePath}.", e
            )
        }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(downloadFaceLandmarkerModel)
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Face detection + 478 face landmarks incl. iris (minSdk 24, ships native libs for all ABIs)
    implementation("com.google.mediapipe:tasks-vision:0.10.14")

    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("androidx.test:core:1.6.1")
}
