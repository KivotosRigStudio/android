import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application") version "8.13.0"
    id("org.jetbrains.kotlin.android") version "2.2.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
}

// Platform debug signing uses the SDK defaults. No repository signing material.
val studioAppId = "io.github.kivotos.studio"
val studioScheme = "kivotosrig"

// One self-contained APK per invocation. Never rely on split installation,
// an app store, or a network fetch. Defaults preserve the original dual-ABI APK.
val supportedStudioAbis = setOf("arm64-v8a", "x86_64")
val studioAbi = providers.gradleProperty("studioAbi").getOrElse("universal")
require(studioAbi == "universal" || studioAbi in supportedStudioAbis) {
    "studioAbi must be arm64-v8a, x86_64, or universal"
}
val studioPackaging = providers.gradleProperty("studioPackaging").getOrElse("direct")
require(studioPackaging in setOf("direct", "compact")) {
    "studioPackaging must be direct or compact"
}

val unityRepo = rootProject.file(providers.gradleProperty("unityRepo").getOrElse("unity-export/host-maven"))
val unityAar = unityRepo.resolve("io/github/kivotos/player/unity-player/0.5/unity-player-0.5.aar")
val hasUnityPlayer = unityAar.isFile
if (providers.gradleProperty("unityRepo").isPresent)
    require(hasUnityPlayer) { "Missing published Unity Android player in $unityRepo" }

// A missing player may be useful while prototyping the workbench, never for shipping.
val pinnedUnitySha = providers.gradleProperty("studioUnitySha256")
val verifyReleaseUnity by tasks.registering {
    val expectedPlayer = hasUnityPlayer
    val file = unityAar
    val pinProvider = pinnedUnitySha
    val selectedAbi = studioAbi
    val abis = if (studioAbi == "universal") supportedStudioAbis else setOf(studioAbi)
    doLast {
        check(expectedPlayer && file.isFile) { "Release packaging requires a local Unity 0.5 AAR; set -PunityRepo" }
        val pin = pinProvider.orNull
        require(pin != null && pin.matches(Regex("[a-fA-F0-9]{64}"))) {
            "Release packaging requires -PstudioUnitySha256=<approved AAR SHA-256>"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        check(sha.equals(pin, ignoreCase = true)) { "Unity AAR SHA-256 mismatch" }
        ZipFile(file).use { zip ->
            for (abi in abis) for (lib in listOf("unity","il2cpp","main","_burst_generated","c++_shared","swappywrapper")) {
                val path = "jni/$abi/lib$lib.so"
                check((zip.getEntry(path)?.size ?: 0L) > 0L) { "Missing $path in Unity AAR" }
            }
        }
        logger.lifecycle("HAS_UNITY_PLAYER=true sha256=$sha abi=$selectedAbi")
    }
}
tasks.configureEach {
    if (name in setOf("packageRelease","packageReleaseBundle","bundleRelease","assembleRelease"))
        dependsOn(verifyReleaseUnity)
}

if (hasUnityPlayer) configurations.configureEach {
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
}

android {
    namespace = "io.github.kivotos.studio"
    compileSdk = 36
    ndkVersion = "27.2.12479018"
    externalNativeBuild { ndkBuild { path = file("src/main/jni/Android.mk") } }

    defaultConfig {
        applicationId = studioAppId
        manifestPlaceholders["studioAppLabel"] = "Kivotos Rig Studio"
        manifestPlaceholders["studioUriScheme"] = studioScheme
        buildConfigField("String", "STUDIO_URI_SCHEME", "\"$studioScheme\"")
        ndk { abiFilters += if (studioAbi == "universal") supportedStudioAbis else setOf(studioAbi) }
        minSdk = 30
        targetSdk = 36
        versionCode = if (hasUnityPlayer) 5 else 4
        versionName = (if (hasUnityPlayer) "0.5" else "0.4")
        buildConfigField("boolean", "HAS_UNITY_PLAYER", hasUnityPlayer.toString())
    }

    packaging {
        // Compact saves transfer bytes, but requires extracting native code on install.
        // Direct keeps page-aligned libraries and DEX available for memory mapping.
        jniLibs.useLegacyPackaging = studioPackaging == "compact"
        dex.useLegacyPackaging = studioPackaging == "compact"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),"proguard-rules.pro")
        }
    }

    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }
    if (hasUnityPlayer) {
        sourceSets["main"].java.srcDir("src/unity/java")
        for (type in listOf("debug", "release"))
            sourceSets[type].manifest.srcFile("src/unity/AndroidManifest.xml")
        androidResources.noCompress += listOf("unity3d", "ress", "resource", "obb", "bundle", "unityexp")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Only these old offline reference fixtures are consumed by androidTest.
// Leave debug intact for its probes; never wildcard future runtime additions.
androidComponents {
    // The offline guide is now Compose; never ship old Web screenshots.
    onVariants(selector().all()) { variant -> variant.androidResources.ignoreAssetsPatterns.add("<dir>guide") }
    onVariants(selector().withBuildType("release")) { release ->
        release.androidResources.ignoreAssetsPatterns.addAll(
            listOf(
                "exCamera.json",
                "exCameraCuts.json",
                "jpExActorHashes.json",
                "jpExCameraMasks.json",
                "jpExCameraPrograms.json",
                "jpExCastMotions.json",
                "jpExCharacterMaterials.json",
                "jpExCinematicActors.json",
                "jpExCutinDefaults.json",
                "jpExDepthPrograms.json",
                "jpExEffectTextureTransforms.json",
                "jpExEmbeddedSkins.json",
                "jpExEntrances.json",
                "jpExFinalBloomPrograms.json",
                "jpExGrabCameras.json",
                "jpExLighting.json",
                "jpExMouthEvents.json",
                "jpExNative.json",
                "jpExParticleSortingLayers.json",
                "jpExPostShaders.json",
                "jpExRenderPipeline.json",
                "jpExRigidMeshes.json",
                "jpExSkinRoots.json",
                "jpExVisibility.json",
            )
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    if (hasUnityPlayer) implementation("io.github.kivotos.player:unity-player:0.5") { isChanging = true }
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("org.brotli:dec:0.1.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.google.code.gson:gson:2.11.0")
}
