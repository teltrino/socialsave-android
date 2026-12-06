import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val targetAbi = providers.gradleProperty("targetAbi").orNull
require(targetAbi == null || targetAbi in supportedAbis) {
    "targetAbi must be one of ${supportedAbis.joinToString()}"
}
android {
    namespace = "com.sahab.downloader"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.sahab.downloader"
        minSdk = 31
        targetSdk = 35
        versionCode = 19
        versionName = "1.5.2"
        testInstrumentationRunner = "com.sahab.downloader.DocumentationScreens"
        ndk { abiFilters += targetAbi?.let(::listOf) ?: supportedAbis }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    packaging { jniLibs.useLegacyPackaging = true }
    val signingFile = rootProject.file(providers.gradleProperty("signingProperties").orElse(".tools/signing.properties").get())
    if (signingFile.exists()) {
        val keys = Properties().apply { signingFile.inputStream().use { load(it) } }
        signingConfigs {
            create("personal") {
                storeFile = rootProject.file(keys.getProperty("storeFile"))
                storePassword = keys.getProperty("storePassword")
                keyAlias = keys.getProperty("keyAlias")
                keyPassword = keys.getProperty("keyPassword")
            }
        }
        buildTypes.getByName("release") { signingConfig = signingConfigs.getByName("personal") }
    }
}
dependencies {
    implementation(project(":core"))
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    testImplementation("junit:junit:4.13.2")
}
