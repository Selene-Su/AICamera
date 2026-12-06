import java.security.MessageDigest
import java.net.URI

plugins {
    alias(libs.plugins.android.application)
}

val personalCloud = providers.gradleProperty("personalCloud").orNull == "true"
if (personalCloud) apply(from = "personal-cloud.gradle")

val cameraBSdkPath = "modules/camera-b-sdk"
val cameraBSdk = rootProject.file(cameraBSdkPath)
val cameraBRuntimeFiles = listOf("dist/**/*.js", "assets/**", "licenses/**", "public/licenses/**", "ASSETS.json")
val cameraBAssets = layout.buildDirectory.dir("generated/cameraBAssets").get().asFile
val packageCameraB by tasks.registering(Sync::class) {
    from(cameraBSdk) { include(cameraBRuntimeFiles); into("camera-b") }
    into(cameraBAssets)
    doFirst { check(cameraBSdk.resolve("dist/index.js").isFile) { "Missing $cameraBSdkPath/dist/index.js" } }
}

// Fingerprint the exact source/configuration snapshot even without Git metadata.
val diagnosticDigest = MessageDigest.getInstance("SHA-256")
val diagnosticInputs = rootProject.fileTree(rootProject.projectDir) {
    include("app/src/**", "app/build.gradle.kts", "build.gradle.kts", "settings.gradle.kts",
        "gradle.properties", "gradlew", "gradle/**")
    if (personalCloud) include("app/personal-cloud.gradle", "server/*.py")
    include(cameraBRuntimeFiles.map { "$cameraBSdkPath/$it" })
}.files.sortedBy { it.relativeTo(rootProject.projectDir).invariantSeparatorsPath }
diagnosticInputs.forEach { input ->
    diagnosticDigest.update(input.relativeTo(rootProject.projectDir).invariantSeparatorsPath.toByteArray())
    diagnosticDigest.update(0.toByte())
    input.inputStream().use { stream ->
        val buffer = ByteArray(8192)
        while (true) {
            val size = stream.read(buffer)
            if (size < 0) break
            diagnosticDigest.update(buffer, 0, size)
        }
    }
}
val diagnosticSourceSha256 = diagnosticDigest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }

// URL of our backend only. Provider credentials belong to its process.
val cloudCameraUrl = providers.gradleProperty("cloudCameraUrl").orNull?.trim()?.trimEnd('/')
require(cloudCameraUrl.isNullOrEmpty() || URI(cloudCameraUrl).let {
    it.host != null && it.userInfo == null && it.query == null && it.fragment == null &&
        (it.scheme == "https" || (it.scheme == "http" && it.host in setOf("127.0.0.1", "localhost")))
}) { "cloudCameraUrl must be an HTTPS backend URL or HTTP loopback address" }

android {
    namespace = "com.example.ai_camera"
    // Platform test libraries keep device tests independent of new Maven test dependencies.
    useLibrary("android.test.runner", false)
    useLibrary("android.test.base", false)
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.ai_camera"
        minSdk = 24
        if (personalCloud) ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        targetSdk = 37
        versionCode = 19
        versionName = "0.8.1"
        testInstrumentationRunner = "com.example.ai_camera.ai.runtime.CompatibilityTestRunner"
        buildConfigField("String", "CLOUD_CAMERA_URL", "\"${cloudCameraUrl.orEmpty()}\"")
        buildConfigField("String", "SOURCE_SNAPSHOT_SHA256", "\"$diagnosticSourceSha256\"")
        buildConfigField("String", "CAMERAX_VERSION", "\"${libs.versions.camerax.get()}\"")
        buildConfigField("String", "MEDIAPIPE_VERSION", "\"${libs.versions.mediapipe.get()}\"")
    }

    buildFeatures { buildConfig = true }
    sourceSets.getByName("main").kotlin.directories.add(if (personalCloud) "src/personal/java" else "src/remote/java")
    sourceSets.getByName("main").assets.directories.add(cameraBAssets.path)

    // Installable, non-debuggable build for lower-overhead on-device profiling.
    buildTypes {
        val developmentBackend = cloudCameraUrl ?: "http://127.0.0.1:8787"
        getByName("debug") {
            buildConfigField("String", "CLOUD_CAMERA_URL", "\"$developmentBackend\"")
        }
        create("benchmark") {
            initWith(getByName("release"))
            buildConfigField("String", "CLOUD_CAMERA_URL", "\"$developmentBackend\"")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            // Main-device delivery; Debug retains other ABIs for emulator development.
            ndk { abiFilters += "arm64-v8a" }
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    androidResources {
        noCompress += listOf("tflite", "task")
    }

    // QNN loads its host, stub and DSP skeleton libraries by filesystem path.
    packaging { jniLibs { useLegacyPackaging = true } }
}

tasks.named("preBuild") { dependsOn(packageCameraB) }

dependencies {
    coreLibraryDesugaring(libs.desugar)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.camera.media3)
    implementation(libs.androidx.media3.effect)
    implementation(libs.mediapipe.vision)
    implementation(libs.opencv)
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    implementation(libs.litert.qnn)
    implementation(libs.qnn.runtime)
    // Bundled baseline only in Debug: ML Kit providers/model metadata need a real Application.
    // Benchmark and release use the bundled YOLO detector.
    debugImplementation("com.google.mlkit:object-detection:17.0.2")
    // LiteRT's delivery dependency pulls Fragment 1.1; Activity Result requires Fragment 1.3+.
    implementation("androidx.fragment:fragment:1.9.1")
    testImplementation(libs.junit)
}
