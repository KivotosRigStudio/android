import java.util.zip.ZipFile

plugins {
    id("com.android.application") version "8.13.0"
    id("org.jetbrains.kotlin.android") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
}

val legacy = file("../../android/app/src/main")
val abi = providers.gradleProperty("studioAbi").getOrElse("arm64-v8a")
val supported = setOf("arm64-v8a", "x86_64")
val abis = if (abi == "universal") supported else setOf(abi.also { require(it in supported) })
val rc = providers.gradleProperty("studioRcVersion").orNull
val player = file("../builds/Android/UnityExport/host-maven/io/github/kivotos/player/unity-player/0.5/unity-player-0.5.aar")
check(player.isFile) { "请先运行 tools/android.ps1 -Step Player" }
ZipFile(player).use {
    for (arch in abis) {
        check(it.getEntry("jni/$arch/libil2cpp.so") != null) { "Unity Library 不含 $arch，请重新构建播放器" }
    }
}

android {
    namespace = "io.github.kivotos.studio"
    compileSdk = 36

    defaultConfig {
        applicationId = if (rc == null) "io.github.kivotos.studio.nativeplayer" else "io.github.kivotos.studio.repair1216.validation"
        manifestPlaceholders["studioAppLabel"] = if (rc == null) "Kivotos Rig Studio" else "Kivotos Rig Studio RC"
        minSdk = 30
        targetSdk = 36
        versionName = rc ?: "1.0-local"
        versionCode = if (rc == null) 1 else {
            val match = requireNotNull(Regex("""(0|[1-9]\d{0,2})\.(0|[1-9]\d{0,2})-rc\.([1-9]\d{0,2})""").matchEntire(rc))
            val (major, minor, build) = match.destructured
            major.toInt() * 1000000 + minor.toInt() * 1000 + build.toInt()
        }
        ndk { abiFilters += abis }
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
    packaging {
        jniLibs.useLegacyPackaging = true
        if (rc != null) dex.useLegacyPackaging = true
    }
    buildTypes {
        release {
            if (rc == null) signingConfig = signingConfigs.getByName("debug")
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
