import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

// 同版本号的本地重编也必须能识别尚未重启的旧进程。
val inputDigest = MessageDigest.getInstance("SHA-256")
val moduleInputs = fileTree("src/main") + files("build.gradle.kts", "../gradle/libs.versions.toml")
moduleInputs.sortedBy { it.relativeTo(rootDir).path }.forEach {
    inputDigest.update(it.relativeTo(rootDir).invariantSeparatorsPath.toByteArray())
    inputDigest.update(MessageDigest.getInstance("SHA-256").digest(it.readBytes()))
}
val receiverBuild = inputDigest.digest().joinToString("") { "%02x".format(it) }

android {
    namespace = "im.ixz.mirecorderextender"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "im.ixz.mirecorderextender"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "RECEIVER_BUILD", "\"$receiverBuild\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel)
    testImplementation(libs.junit)
    debugImplementation(libs.compose.test.manifest)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
