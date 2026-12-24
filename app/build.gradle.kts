import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/** The https base URL of turnip-farm, as iOS's `TURNIP_FARM_ENDPOINT` Info.plist key. Blank hides every farm feature. */
val farmEndpoint: String = providers.gradleProperty("turnip.farmEndpoint").getOrElse("https://turnip.hoie.kim")

/** The OTA trick-model poll's base URL, as iOS's `TURNIP_MODEL_UPDATE_ENDPOINT`. Blank switches the poll off. */
val modelUpdateEndpoint: String =
    providers.gradleProperty("turnip.modelUpdateEndpoint").getOrElse("https://turnip.hoie.kim")

/**
 * The OAuth web client ID Sign in with Google asks Google for an ID token against — the Android counterpart of
 * the Sign in with Apple capability. Blank leaves sign-in unavailable, so contributing can't be switched on.
 */
val googleServerClientId: String = providers.gradleProperty("turnip.googleServerClientId").getOrElse("")

/**
 * Fetches a pose-model artifact from the `hoiekim/turnip-ml` `pose-models-v1` GitHub Release into the app's assets
 * and verifies its SHA-256 checksum, matching turnip-ios's `Turnip/Models/README.md` and `ci_scripts/ci_post_clone.sh`.
 * Model binaries are never committed. The app builds and runs without them, but nothing pose-related works, so a failed
 * download warns instead of failing the build. Skipped with `--offline` or `-Pturnip.skipModelDownload=true`.
 */
abstract class DownloadPoseModel : DefaultTask() {
    @get:OutputFile
    abstract val target: RegularFileProperty

    @get:Input
    abstract val url: Property<String>

    @get:Input
    abstract val sha256: Property<String>

    @get:Input
    abstract val skip: Property<Boolean>

    @TaskAction
    fun download() {
        val file = target.get().asFile
        if (file.exists() && file.sha256() == sha256.get()) return
        if (skip.get()) {
            logger.warn("Pose model not downloaded (offline or skipped): $file. Pose analysis needs it.")
            return
        }
        val partial = File(file.parentFile, file.name + ".part")
        try {
            file.parentFile.mkdirs()
            var connection = URI(url.get()).toURL().openConnection() as HttpURLConnection
            var redirects = 0
            while (connection.responseCode in 300..399 && redirects < 10) {
                val next = connection.getHeaderField("Location")
                connection.disconnect()
                connection = URI(connection.url.toString()).resolve(next).toURL()
                    .openConnection() as HttpURLConnection
                redirects++
            }
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            connection.inputStream.use { input -> partial.outputStream().use { input.copyTo(it) } }
            val actual = partial.sha256()
            check(actual == sha256.get()) { "checksum $actual, expected ${sha256.get()}" }
            partial.renameTo(file)
            logger.lifecycle("Downloaded pose model artifact to $file")
        } catch (e: Exception) {
            partial.delete()
            logger.warn("Could not download ${file.name} (${e.message}). See README.md to fetch it by hand.")
        }
    }

    private fun File.sha256(): String = MessageDigest.getInstance("SHA-256").let { digest ->
        inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}

private const val poseModelsBaseUrl = "https://github.com/hoiekim/turnip-ml/releases/download/pose-models-v1"

val skipModelDownload = providers.gradleProperty("turnip.skipModelDownload").map { it.toBoolean() }
    .orElse(gradle.startParameter.isOffline)

fun registerPoseArtifactTask(name: String, filename: String, sha256Hex: String) =
    tasks.register<DownloadPoseModel>(name) {
        group = "turnip"
        description = "Fetches and verifies $filename into src/main/assets/models."
        target.set(layout.projectDirectory.file("src/main/assets/models/$filename"))
        url.set("$poseModelsBaseUrl/$filename")
        sha256.set(sha256Hex)
        skip.set(skipModelDownload)
        outputs.upToDateWhen { target.get().asFile.exists() }
    }

val downloadRtmDetModel = registerPoseArtifactTask(
    name = "downloadRtmDetModel",
    filename = "rtmdet_nano_person_fp16.tflite",
    sha256Hex = "0677087112339a07da318313724993433fa02b82d5dcf25ee5cbb4e32fa615fa",
)
val downloadRtmPoseModel = registerPoseArtifactTask(
    name = "downloadRtmPoseModel",
    filename = "rtmpose_t_256x192_fp16.tflite",
    sha256Hex = "6367badd7ff3897ac5dea634896cedd0f24ef3bfbe6a360bc53b31b54cfc1a4f",
)
val downloadRtmPoseCalibration = registerPoseArtifactTask(
    name = "downloadRtmPoseCalibration",
    filename = "calibration_rtmpose_t.json",
    sha256Hex = "d623e3e6c8f60fdda1895a929c77793b0c03a80e539ad64abebfaa061d0c235f",
)

val downloadPoseModel = tasks.register("downloadPoseModel") {
    group = "turnip"
    description = "Fetches and verifies the RTMPose-t artifacts (pose-models-v1) into src/main/assets/models."
    dependsOn(downloadRtmDetModel, downloadRtmPoseModel, downloadRtmPoseCalibration)
}

tasks.named("preBuild") { dependsOn(downloadPoseModel) }

/**
 * The Play listing's graphics (marketing/play-store/README.md) render the app's screens on the JVM with Paparazzi.
 * It joins the build only when -Pturnip.playStoreGraphics is set, so the unit tests CI runs keep the plain-JVM
 * classpath they are written for (docs/PORTING.md §6) and its renderer is never downloaded there.
 */
val playStoreGraphics: Boolean = providers.gradleProperty("turnip.playStoreGraphics").isPresent
if (playStoreGraphics) apply(plugin = "app.cash.paparazzi")

/**
 * The versionCode of this build. Play keeps every versionCode it has been sent, so each upload needs a higher one: the
 * release workflow derives it from its run number. Local builds, which never reach Play, stay at 1.
 */
val playVersionCode: Int = providers.gradleProperty("turnip.versionCode").map(String::toInt).getOrElse(1)

/**
 * The Play upload keystore, when -Pturnip.uploadKeystore names one. Its passwords and alias come from the environment
 * (TURNIP_UPLOAD_STORE_PASSWORD, TURNIP_UPLOAD_KEY_ALIAS, TURNIP_UPLOAD_KEY_PASSWORD), never from a committed file.
 */
val uploadKeystore: File? = providers.gradleProperty("turnip.uploadKeystore").orNull?.let(::file)

fun uploadSigningEnv(name: String): String = providers.environmentVariable(name).orNull
    ?: throw GradleException("-Pturnip.uploadKeystore is set but $name is not")

fun String.asBuildConfigString() = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.hoiekim.turnip"
    // Compose's current libraries compile against Android 17's QPR2 API surface (37.2); targetSdk stays at 36.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.hoiekim.turnip"
        // Android 10: scoped storage and MediaStore's pending-item writes, the floor everything here is built on.
        minSdk = 29
        targetSdk = 36
        // versionName is the release, iOS's MARKETING_VERSION. Play refuses a bundle whose versionCode it has already
        // seen, so the release workflow (.github/workflows/release.yml) passes a fresh one per upload as
        // -Pturnip.versionCode; a local build without it is 1.
        versionCode = playVersionCode
        versionName = "1.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "TURNIP_FARM_ENDPOINT", farmEndpoint.asBuildConfigString())
        buildConfigField("String", "TURNIP_MODEL_UPDATE_ENDPOINT", modelUpdateEndpoint.asBuildConfigString())
        buildConfigField("String", "TURNIP_GOOGLE_SERVER_CLIENT_ID", googleServerClientId.asBuildConfigString())

        ndk {
            // LiteRT ships these; x86_64 covers the emulator.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        if (uploadKeystore != null) {
            create("upload") {
                storeFile = uploadKeystore
                storePassword = uploadSigningEnv("TURNIP_UPLOAD_STORE_PASSWORD")
                keyAlias = uploadSigningEnv("TURNIP_UPLOAD_KEY_ALIAS")
                keyPassword = uploadSigningEnv("TURNIP_UPLOAD_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the Play upload key when -Pturnip.uploadKeystore names one (the release workflow), and
            // debug-signed otherwise, so `./gradlew installRelease` works out of the box.
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // The pose model is memory-mapped straight out of the APK, which needs it stored uncompressed.
        noCompress += listOf("tflite")
    }

    testOptions {
        unitTests {
            // android.util.Log and friends answer defaults in plain JVM tests instead of throwing.
            isReturnDefaultValues = true
            all {
                it.maxHeapSize = "1g"
                // The JVM test host's sandbox (`foundation.JvmTestHost`): where a test that reaches a `.shared`
                // store writes, as XCTest's app host gives the iOS tests a sandbox. Emptied before every run.
                val hostRoot = layout.buildDirectory.dir("tmp/jvmTestHost/${it.name}").get().asFile.absolutePath
                it.systemProperty("turnip.jvmTestRoot", hostRoot)
                it.doFirst { File(hostRoot).deleteRecursively() }
                if (playStoreGraphics) {
                    val graphics = rootProject.file("marketing/play-store").absolutePath
                    it.systemProperty("turnip.playStoreGraphicsDir", graphics)
                }
            }
        }
    }

    lint {
        // The SwiftLint `--strict` counterpart: a warning fails the build too.
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = false
        lintConfig = file("lint.xml")
    }

    sourceSets {
        // Fixtures both the JVM tests and the device tests use (the Swift test target shares them by being one target).
        getByName("test").kotlin.directories.add("src/sharedTest/java")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/java")
        if (playStoreGraphics) {
            getByName("test").kotlin.directories.add("src/playStoreGraphics/java")
            getByName("test").resources.directories.add("src/playStoreGraphics/resources")
        }
    }

    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=kotlin.ExperimentalStdlibApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
        )
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    // Credential Manager pulls in fragment 1.2.5 at compile time; the activity result API needs 1.3 or later.
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.litert)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.work.testing)
}
