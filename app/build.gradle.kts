import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

// 只从当前检出和已提交的版本文件计算，不能由外部直接指定版本号。
fun git(vararg args: String) = providers.exec {
    workingDir(rootDir)
    commandLine("git", *args)
}.standardOutput.asText.get().trim()

check(git("rev-parse", "--is-shallow-repository") == "false") { "需要完整 Git 历史" }
val commitCount = git("rev-list", "--first-parent", "--count", "HEAD").toLong()
val channel = providers.gradleProperty("releaseChannel").orElse("test").get()
require(channel == "test" || channel == "stable") { "releaseChannel 仅支持 test 或 stable" }
val baseVersion = rootProject.file("gradle.properties").inputStream().use {
    Properties().apply { load(it) }.getProperty("VERSION_NAME")
}
require(baseVersion.matches(Regex("""(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)"""))) {
    "VERSION_NAME 应为 X.Y.Z"
}
val buildNumber = 2 * commitCount + if (channel == "stable") 1 else 0
require(buildNumber in 1..2_100_000_000L) { "versionCode 越界" }

// 同版本号的本地重编也必须能识别尚未重启的旧进程。
val inputDigest = MessageDigest.getInstance("SHA-256")
val moduleInputs = fileTree("src/main") + files("build.gradle.kts", "proguard-rules.pro", "../gradle/libs.versions.toml")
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
        versionCode = buildNumber.toInt()
        versionName = if (channel == "stable") baseVersion else "$baseVersion-test.$buildNumber"
        buildConfigField("String", "RECEIVER_BUILD", "\"$receiverBuild\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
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
