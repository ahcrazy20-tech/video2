import java.util.zip.ZipFile
import java.io.File
import java.net.URI
import java.security.MessageDigest
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val egyptianTtsEnabled = providers.gradleProperty("egyptianTts").map { it == "true" }.orElse(false)
val egyptianLibs = layout.buildDirectory.dir("generated/egyptian/jniLibs")
val egyptianNotices = layout.buildDirectory.dir("generated/egyptian/assets")
val offlineLibs = layout.buildDirectory.dir("generated/offline/jniLibs")
val offlineNotices = layout.buildDirectory.dir("generated/offline/assets")
// The full ONNX Runtime library, extracted from its AAR so the app's own jniLibs (which win over library copies) carry it.
// Moonshine bundles a reduced libonnxruntime.so of the same version that cannot load .onnx models.
val ortLibs = layout.buildDirectory.dir("generated/ort/jniLibs")
val sherpaAar = layout.buildDirectory.file("pinned/sherpa-onnx-static-2.0.4.aar")
val fetchSherpaAar by tasks.registering {
    outputs.file(sherpaAar)
    doLast {
        val dest = sherpaAar.get().asFile
        dest.parentFile.mkdirs()
        val temp = File(dest.parentFile, dest.name + ".tmp")
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val connection = URI(url).toURL().openConnection().apply {
                connectTimeout = 30000
                readTimeout = 60000
            }
            connection.getInputStream().use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            check(temp.length() == 42076452L) { "Unexpected Sherpa AAR size" }
            temp.inputStream().use { input ->
                val buffer = ByteArray(262144)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) } ==
                "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087") { "Sherpa checksum mismatch" }
            check(temp.renameTo(dest)) { "Could not install Sherpa AAR" }
        } finally { temp.delete() }
    }
}
val sherpaDependency = files(sherpaAar).builtBy(fetchSherpaAar)
val ortAar by configurations.creating { isCanBeConsumed = false; isCanBeResolved = true }
// A local/release operator can use the original signing key without putting it in the repo.
// Unconfigured CI still uses its own debug signing key; that is not an upgrade guarantee.
val signingStore = providers.environmentVariable("VIDEO2_SIGNING_STORE").orNull
fun signingSecret(name: String): String = providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }
    ?: error("$name is required with VIDEO2_SIGNING_STORE")

android {
    if (egyptianTtsEnabled.get()) {
        sourceSets.getByName("main").jniLibs.srcDir(egyptianLibs)
        sourceSets.getByName("main").assets.srcDir(egyptianNotices)
    }
    sourceSets.getByName("main").jniLibs.srcDir(offlineLibs)
    sourceSets.getByName("main").jniLibs.srcDir(ortLibs)
    sourceSets.getByName("main").assets.srcDir(offlineNotices)
    namespace = "com.ahcrazy.video2"
    compileSdk = 34
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "com.ahcrazy.video2"
        buildConfigField("boolean", "EGYPTIAN_TTS_PACKAGED", egyptianTtsEnabled.get().toString())
        minSdk = 26
        targetSdk = 34
        // CI passes VERSION_CODE (its run number) so every published build is newer than the last; the in-app updater compares it
        versionCode = (System.getenv("VERSION_CODE")?.toIntOrNull() ?: 29)
        versionName = "2.11.0"
        // The commit this APK was built from, shown in Settings.
        buildConfigField("String", "BUILD_REF", "\"${System.getenv("GITHUB_SHA")?.take(7) ?: "local"}\"")
        // Keep the same ABI as the existing offline APK. The Moonshine AAR also
        // ships other ABIs, but they don't have the rest of Kadr's local runtimes.
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    // One fixed key for every CI build, so updates install over the previous build. An operator can still override it with their own key.
    signingConfigs.getByName("debug").apply {
        storeFile = file("sideload.jks"); storePassword = "video2sideload"
        keyAlias = "video2"; keyPassword = "video2sideload"
    }
    if (signingStore != null) signingConfigs.getByName("debug").apply {
        storeFile = file(signingStore).also { check(it.isFile) { "VIDEO2_SIGNING_STORE is not a file" } }
        storePassword = signingSecret("VIDEO2_SIGNING_STORE_PASSWORD")
        keyAlias = signingSecret("VIDEO2_SIGNING_KEY_ALIAS")
        keyPassword = signingSecret("VIDEO2_SIGNING_KEY_PASSWORD")
    }

    buildTypes {
        // This is the build CI publishes and people install. A debuggable app runs ART in its slow mode (no ahead-of-time code from
        // profiles, limited inlining, debug-mode dexing), which makes Compose scrolling and every start visibly slower. The code is
        // still not shrunk (no R8, `isMinifyEnabled` stays false) and the signing key is unchanged, so updates install over the old build.
        debug {
            isDebuggable = false
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            if (System.getenv("GITHUB_ACTIONS") == "true") test.addTestListener(object : TestListener {
                override fun beforeSuite(suite: TestDescriptor) = Unit
                override fun beforeTest(test: TestDescriptor) = Unit
                override fun afterSuite(suite: TestDescriptor, result: TestResult) = Unit
                override fun afterTest(test: TestDescriptor, result: TestResult) {
                    if (result.resultType == TestResult.ResultType.FAILURE) {
                        val detail = "${test.className}.${test.name}: ${result.exception}".take(900)
                            .replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
                        println("::error title=Android test failure::$detail")
                    }
                }
            })
        }
    }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        // Moonshine and the ONNX Runtime AAR both ship libonnxruntime.so (Moonshine's copy is replaced by the full one, 1.25.1).
        jniLibs { pickFirsts += "**/libonnxruntime.so" }
    }
}

val sdkDir = androidComponents.sdkComponents.sdkDirectory
if (egyptianTtsEnabled.get()) {
    val compileEgyptianTts by tasks.registering(Exec::class) {
        val source = rootProject.file("experimental/egyptian-tts")
        inputs.dir(source).withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.dirs(egyptianLibs, egyptianNotices)
        outputs.cacheIf { true }
        doFirst {
            commandLine("bash", File(source, "build-android.sh"),
                layout.buildDirectory.dir("intermediates/egyptian").get().asFile,
                egyptianLibs.get().asFile, sdkDir.get().asFile, egyptianNotices.get().asFile)
        }
    }
    tasks.named("preBuild") { dependsOn(compileEgyptianTts) }
    tasks.matching { it.name.startsWith("merge") && (it.name.endsWith("JniLibFolders") || it.name.endsWith("Assets")) }
        .configureEach { dependsOn(compileEgyptianTts) }
}
val compileOfflineRuntimes by tasks.registering(Exec::class) {
    val script = rootProject.file("tools/build-offline.sh")
    // Relative paths, so the same sources give the same cache key on every machine.
    inputs.file(script).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("buildScript")
    inputs.dir(rootProject.file("native")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("nativeSources")
    outputs.dirs(offlineLibs, offlineNotices)
    // Building the speech, translation and Bergamot engines for arm64 takes about 8 of the 10 minutes of every CI run, and the result only
    // depends on the script and the native sources (the engine sources it downloads are pinned by hash). The local build cache
    // (kept between CI runs by setup-gradle, written by builds of main) hands the finished libraries back when neither changed.
    outputs.cacheIf("the engines are rebuilt only when the script or the native sources change") { true }
    doFirst {
        commandLine("bash", script, "android", layout.buildDirectory.dir("intermediates/offline").get().asFile,
            offlineLibs.get().asFile, sdkDir.get().asFile, offlineNotices.get().asFile)
    }
}
val extractOrtRuntime by tasks.registering(Copy::class) {
    from({ zipTree(ortAar.singleFile) }) {
        include("jni/arm64-v8a/libonnxruntime.so")
        eachFile { path = "arm64-v8a/libonnxruntime.so" }
        includeEmptyDirs = false
    }
    into(ortLibs)
}
tasks.named("preBuild") { dependsOn(extractOrtRuntime) }
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach { dependsOn(extractOrtRuntime) }
// Order packaging's jniLibs merge explicitly as well as preBuild.
tasks.named("preBuild") { dependsOn(compileOfflineRuntimes) }
tasks.matching { it.name.startsWith("merge") && (it.name.endsWith("JniLibFolders") || it.name.endsWith("Assets")) }
    .configureEach { dependsOn(compileOfflineRuntimes) }

// The existing APK workflow verifies that the assembled debug APK includes the baseline and accelerated engines.
val verifyOfflineDebugApk by tasks.registering {
    dependsOn("packageDebug")
    doLast {
        val apks = layout.buildDirectory.dir("outputs/apk/debug").get().asFile.listFiles()
            .orEmpty().filter { it.extension == "apk" }
        check(apks.isNotEmpty()) { "No debug APK was produced" }
        for (apk in apks) ZipFile(apk).use { zip ->
            for (engine in listOf("whisper", "whisper_fp16", "whisper_fp16_dotprod", "whisper_vulkan", "hymt", "hymt_dotprod")) {
                check(zip.getEntry("lib/arm64-v8a/libvideo2_$engine.so") != null) {
                    "${apk.name} is missing the on-device $engine runtime"
                }
            }
            for (engine in listOf("foxlet", "moonshine-jni", "sherpa-onnx-jni")) {
                check(zip.getEntry("lib/arm64-v8a/lib$engine.so") != null) { "${apk.name} is missing the $engine runtime" }
            }
            if (egyptianTtsEnabled.get()) {
                check(zip.getEntry("lib/arm64-v8a/libkader_egyptian_tts.so") != null) { "Missing Egyptian TTS runtime" }
                check(zip.getEntry("assets/licenses/egyptian-tts/LICENSE") != null) { "Missing Egyptian TTS license" }
            }
            check(zip.getEntry("assets/licenses/foxlet-THIRD-PARTY.txt") != null) { "Missing Foxlet notices" }
            // The baseline profile (src/main/baseline-prof.txt + the libraries' own) must be inside, or ART never compiles the app ahead of time.
            check(zip.getEntry("assets/dexopt/baseline.prof") != null) { "${apk.name} carries no baseline profile (assets/dexopt/baseline.prof)" }
            println("baseline.prof in ${apk.name}: ${zip.getEntry("assets/dexopt/baseline.prof").size} bytes")
            // Music separation needs the full ONNX Runtime (about 19 MB), not Moonshine's reduced copy (about 6 MB).
            check((zip.getEntry("lib/arm64-v8a/libonnxruntime.so")?.size ?: 0L) > 15L * 1024 * 1024) {
                "${apk.name} packaged the reduced libonnxruntime.so, so music separation cannot load its model"
            }
            check(zip.entries().asSequence().none { it.name.endsWith(".gguf") ||
                it.name.substringAfterLast('/') in setOf("encoder.ort", "decoder_kv.ort", "model.enar.intgemm.alphas.bin") ||
                it.name.substringAfterLast('/').let { name -> name.startsWith("ggml-") && name.endsWith(".bin") } }) {
                "Model weights must remain outside the APK"
            }
        }
    }
}
tasks.matching { it.name == "assembleDebug" }.configureEach { dependsOn(verifyOfflineDebugApk) }

dependencies {
    implementation(sherpaDependency)
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation(libs.androidx.core.ktx)
    // Installs the baseline profile (src/main/baseline-prof.txt) on the first run of a sideloaded build; Play does this by itself.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    // Chromecast sender (the TV pulls the exported dubbed MP4 from the phone over Wi-Fi).
    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.hls)
    implementation(libs.androidx.media3.dash)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.okhttp)
    // Bundles ORT 1.23.2. Re-audit the CPU guard in MoonshineCompatibility.kt before upgrading.
    implementation("ai.moonshine:moonshine-voice:0.1.6")
    // Runs the optional music-separation model, the offline dubbing voices and the speaker model. 1.25+ has the session switch
    // "mlas.disable_kleidiai" (see CpuFeatures.avoidSmeKernels): 1.23.2 ends the process with SIGILL on phones that advertise SME.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.25.1")
    ortAar("com.microsoft.onnxruntime:onnxruntime-android:1.25.1@aar")
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)
    implementation(libs.coil.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
}
