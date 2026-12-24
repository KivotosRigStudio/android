import java.util.zip.ZipFile

plugins {
    id("com.android.application") version "8.13.0"
    id("org.jetbrains.kotlin.android") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
}

val legacy = file("../../android/app/src/main")
val abi = providers.gradleProperty("studioAbi").getOrElse("arm64-v8a")
val player = file("../builds/Android/UnityExport/host-maven/io/github/kivotos/player/unity-player/0.5/unity-player-0.5.aar")
check(player.isFile) { "请先运行 tools/android.ps1 -Step Player" }
ZipFile(player).use {
    check(it.getEntry("jni/$abi/libil2cpp.so") != null) { "Unity Library 不含 $abi，请重新构建播放器" }
}

android {
    namespace = "io.github.kivotos.studio"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.kivotos.studio.nativeplayer"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0-local"
        ndk { abiFilters += abi }
        buildConfigField("boolean","HAS_UNITY_PLAYER","true")
        buildConfigField("String","STUDIO_URI_SCHEME","\"kivotosnative\"")
    }
    sourceSets["main"].apply {
        java.srcDir(legacy.resolve("java"))
        aidl.srcDir(legacy.resolve("aidl"))
        res.srcDir(legacy.resolve("res"))
        assets.srcDir(legacy.resolve("assets"))
        assets.srcDir("../../index")
    }
    androidResources.noCompress += listOf("unity3d","ress","resource","obb","bundle","unityexp","gz")
    buildFeatures { aidl = true; compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { jniLibs.useLegacyPackaging = true }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),"proguard-rules.pro")
        }
    }
}
kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }
configurations.configureEach { resolutionStrategy.cacheChangingModulesFor(0,"seconds") }

// AIDL 35 writes Windows paths in a Java comment. javac treats the start
// of the unity-native directory name as a Unicode escape even in comments.
if (File.separatorChar == '\\') tasks.matching { it.name.endsWith("Aidl") }.configureEach {
    doLast {
        outputs.files.asFileTree.matching { include("**/IGameFiles.java") }.forEach { file ->
            file.writeText(file.readLines().filterNot { it.startsWith(" * Using:") }.joinToString("\n"))
        }
    }
}

dependencies {
    implementation("io.github.kivotos.player:unity-player:0.5") { isChanging = true }
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("org.brotli:dec:0.1.2")
    testImplementation("junit:junit:4.13.2")
}
