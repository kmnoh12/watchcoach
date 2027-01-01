import com.android.build.api.artifact.SingleArtifact
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")
}

// -PstoreBuild=true: a Play Store build without self-update (see updates/build.gradle.kts).
val storeBuild = providers.gradleProperty("storeBuild").orNull == "true"

android {
    // Personal build: the release-time lintVital pass adds minutes and catches nothing the tests do not.
    lint { checkReleaseBuilds = false }
    namespace = "dev.kyungmin.watchcoach.phone"
    compileSdk = 36

    val channel = if (storeBuild) "store" else "self"
    sourceSets.getByName("main") {
        java.srcDir("src/$channel/kotlin")
        if (!storeBuild) res.srcDir("src/self/res")
    }
    if (!storeBuild) sourceSets.getByName("test").java.srcDir("src/testSelf/kotlin")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        // Must stay the package the installed apps already have; a different id is a separate app with no data and no OTA path.
        applicationId = "dev.kyungmin.kcoach"
        // The store listing has its own permanent id, so it installs beside the OTA build.
        if (storeBuild) {
            applicationId = "app.watchcoach.android"
            // MediaPipe has no armeabi-v7a JNI library. Every delivered ABI must support the camera.
            ndk { abiFilters += setOf("arm64-v8a", "x86", "x86_64") }
        }
        manifestPlaceholders["workoutResultHost"] = if (storeBuild) applicationId!! else "workout"
        // The everyday OTA build sits beside the store build: inverted icon and its own name tell them apart.
        val launcherIcon = if (storeBuild) "@mipmap/ic_launcher" else "@mipmap/ic_launcher_dev"
        manifestPlaceholders["appIcon"] = launcherIcon
        resValue("drawable", "ic_splash", launcherIcon)
        manifestPlaceholders["appIconRound"] = if (storeBuild) "@mipmap/ic_launcher_round" else "@mipmap/ic_launcher_dev_round"
        manifestPlaceholders["appLabel"] = if (storeBuild) "@string/app_name" else "워치코치 개발판"
        minSdk = 29
        targetSdk = 36
        versionCode = 105
        versionName = "0.2.66"
        // Play shares one version space across both devices: the store build uses its own band per device
        // (phone 1xx, watch 2xx - a watch is served the highest code it can run). The OTA counter is untouched.
        if (storeBuild) versionCode = 100_000_000 + versionCode!!
        buildConfigField("boolean", "STORE_BUILD", storeBuild.toString())
        buildConfigField(
            "String",
            "UPDATE_MANIFEST_URL",
            if (storeBuild) "\"\"" else "\"https://github.com/kmnoh12/watchcoach/releases/latest/download/update-phone.json\"",
        )
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }
    androidResources {
        noCompress += "task"
        generateLocaleConfig = true
    }
    if (storeBuild) bundle {
        // The in-app picker on older Android needs locales that differ from the device's languages.
        language { enableSplit = false }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Keep Compose tests in one graphics backend; mixing legacy/native sandboxes can stall idling.
        unitTests.all {
            it.systemProperty("robolectric.graphicsMode", "NATIVE")
            // Loading API 29 resources after the other Robolectric sandboxes exceeds the default 512 MB heap.
            it.maxHeapSize = "1g"
        }
    }
    signingConfigs {
        @Suppress("UNCHECKED_CAST")
        val upload = rootProject.extra["uploadSigning"] as Map<String, String>
        if (storeBuild && upload.size == 4) create("upload") {
            storeFile = file(upload.getValue("storeFile"))
            storePassword = upload.getValue("storePassword")
            keyAlias = upload.getValue("keyAlias")
            keyPassword = upload.getValue("keyPassword")
        }
    }
    buildTypes {
        // Only the Play Store build shrinks and signs "release"; without -PstoreBuild it stays as it was.
        if (storeBuild) getByName("release") {
            signingConfig = signingConfigs.findByName("upload")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // Shrunk build for in-app updates: same debug key, so it installs over debug builds.
        create("ota") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            // Phones that take in-app updates are all 64-bit ARM; x86 and 32-bit copies of the pose engine only add ~35MB.
            ndk { abiFilters += "arm64-v8a" }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
}

// The APK gets a smaller copy of the 3D viewer bundle. src/main/assets/viewer3d is never touched: every tool keeps reading it.
//  - human_v5/*.bin: WGP2 -> WGP3, positions on a 0.1 mm grid (max error 0.087 mm), stored so the APK's deflate packs them ~4x better.
//    Format and reader: decodeMotion in tools/viewer3d/index.html.
//  - data/<exercise>.json: numbers cut to 6 decimals (1 um), except "acts", which the viewer compares exactly.
//  - files nothing loads (build reports, *_fit.json reports, unminified three.js) stay out.
@CacheableTask
abstract class CompactViewerAssets : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val input: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun run() {
        val from = input.get().asFile
        val into = output.get().asFile.apply { deleteRecursively(); mkdirs() }
        val viewer = from.resolve("viewer3d")
        val page = viewer.resolve("index.html")
        // A bundle whose page predates the WGP3 reader keeps its WGP2 motion.
        val readsCompact = page.isFile && "0x33504757" in page.readText()
        if (page.isFile && !readsCompact) logger.warn("viewer3d/index.html cannot read WGP3: 3D motion is packed uncompacted")
        val models = viewer.resolve("exercise_models.json").let { if (it.isFile) it.readText() else "" }
        for (file in from.walkTopDown().filter { it.isFile }) {
            val path = file.relativeTo(from).invariantSeparatorsPath
            val target = into.resolve(path)
            if (unused.matches(path)) {
                check("\"${file.nameWithoutExtension}\"" !in models) { "$path is an exercise model; it cannot be dropped" }
                continue
            }
            target.parentFile.mkdirs()
            when {
                readsCompact && motion.matches(path) -> target.writeBytes(compactMotion(file.readBytes(), path))
                equipment.matches(path) && !path.endsWith("/wgm_manifest.json") -> target.writeText(shortNumbers(file.readText()))
                else -> file.copyTo(target)
            }
        }
    }

    private fun compactMotion(source: ByteArray, path: String): ByteArray {
        val bytes = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN)
        val magic = String(source, 0, 4, Charsets.US_ASCII)
        if (magic == "WGP3") return source // already compact: never quantise twice
        check(magic == "WGP2") { "$path: unknown motion format $magic" }
        val frames = bytes.getInt(4)
        val stride = bytes.getInt(8) * 3
        val total = frames * stride
        val offset = 40 + frames * 4
        check(frames > 0 && source.size == offset + total * 2) { "$path: wrong size" }
        val grid = 1e-4f
        val scale = FloatArray(3) { bytes.getFloat(28 + it * 4) }
        val absolute = IntArray(total)
        val values = IntArray(total)
        for (i in 0 until total) {
            val delta = bytes.getShort(offset + i * 2).toInt()
            absolute[i] = ((if (i >= stride) absolute[i - stride] else 0) + delta) and 0xffff
        }
        for (i in 0 until total) {
            val value = Math.round(absolute[i] * scale[i % 3].toDouble() / grid.toDouble())
            check(value in 0..0xffff) { "$path: motion spans more than 6.5 m" }
            values[i] = value.toInt()
        }
        val result = source.copyOf()
        val header = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
        result[3] = '3'.code.toByte()
        for (axis in 0 until 3) header.putFloat(28 + axis * 4, grid)
        var p = 0
        fun put(residual: Int) {
            val signed = residual.toShort().toInt()
            val zigzag = (signed shl 1) xor (signed shr 31)
            result[offset + p] = zigzag.toByte()
            result[offset + total + p] = (zigzag shr 8).toByte()
            p++
        }
        for (axis in 0 until 3) {
            var previous = 0
            for (i in axis until stride step 3) {
                put(values[i] - previous)
                previous = values[i]
            }
        }
        for (axis in 0 until 3) for (i in axis until stride step 3) {
            var previous = values[i]
            var velocity = 0
            for (frame in 1 until frames) {
                val value = values[frame * stride + i]
                put(value - previous - velocity)
                velocity = value - previous
                previous = value
            }
        }
        return result
    }

    private fun shortNumbers(json: String): String {
        val result = StringBuilder(json.length)
        var copied = 0
        for (match in longNumberOrActs.findAll(json)) {
            if (match.value.startsWith('"')) continue // the whole "acts" array, left as written
            result.append(json, copied, match.range.first)
            result.append(BigDecimal(match.value).setScale(6, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString())
            copied = match.range.last + 1
        }
        return result.append(json, copied, json.length).toString()
    }

    private companion object {
        val motion = Regex("""viewer3d/human_v5/[^/]+\.bin""")
        val equipment = Regex("""viewer3d/data/[^/]+\.json""")
        val unused = Regex("""viewer3d/(three/three\.(core|module)\.js|[^/]+_report\.json|data/[^/]+_fit(_\d+)?\.json)""")
        val longNumberOrActs = Regex(""""acts"\s*:\s*\[[^\]]*]|-?\d+\.\d{7,}(?:[eE][-+]?\d+)?""")
    }
}

androidComponents {
    onVariants { variant ->
        val channel = if (storeBuild) "store" else "self"
        variant.sources.manifests.addStaticManifestFile("src/$channel/AndroidManifest.xml")
    }
    onVariants { variant ->
        val compact = tasks.register<CompactViewerAssets>("compact${variant.name.replaceFirstChar { it.uppercase() }}ViewerAssets")
        variant.artifacts.use(compact)
            .wiredWithDirectories(CompactViewerAssets::input, CompactViewerAssets::output)
            .toTransform(SingleArtifact.ASSETS)
    }
}

// Only the watch app's own classes: the whole jar would replace the phone's androidx resource ids.
val watchClasses = tasks.register<Jar>("watchClassesForTests") {
    dependsOn(":wear:bundleDebugClassesToCompileJar")
    from(zipTree(rootProject.file("wear/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar"))) {
        include("dev/kyungmin/watchcoach/wear/**")
        exclude("dev/kyungmin/watchcoach/wear/R.class", "dev/kyungmin/watchcoach/wear/R\$*.class") // stand-in in src/test/java
    }
    archiveBaseName.set("watch-classes")
    destinationDirectory.set(layout.buildDirectory.dir("watchClasses"))
}

dependencies {
    implementation(project(":updates"))
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    constraints {
        implementation("androidx.fragment:fragment:1.3.6") {
            because("CameraX brings Fragment 1.1.0; ActivityResult camera permissions require Fragment 1.3.0 or newer")
        }
    }
    implementation("com.google.mediapipe:tasks-vision:0.10.35")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("androidx.wear:wear-remote-interactions:1.1.0")
    implementation("com.google.guava:guava:32.0.1-android")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.0")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // TwoDeviceSimulationTest runs the real watch service next to the real phone classes. Test classpath only.
    testImplementation(files(watchClasses))
    testImplementation("androidx.wear:wear-ongoing:1.0.0")
    testImplementation("androidx.health:health-services-client:1.1.0-rc02")
}

// Raw ActivityController tests create real Compose views outside a Compose rule. Running
// those before Compose-rule tests in one Robolectric JVM poisons Compose idling (the
// ActivityController + Compose-rule pair reproduces it). Keep both suites in
// the full gate, but give the Compose rule its own JVM instead of skipping screen tests.
afterEvaluate {
    val unit = tasks.named<org.gradle.api.tasks.testing.Test>("testDebugUnitTest").get()
    val setup = unit.taskDependencies.getDependencies(unit).toList()
    val composeTests = tasks.register<org.gradle.api.tasks.testing.Test>("testDebugCompose") {
        description = "Runs phone Compose/Roborazzi tests in a fresh Robolectric process"
        group = "verification"
        testClassesDirs = unit.testClassesDirs
        classpath = unit.classpath
        systemProperties(unit.systemProperties)
        listOf("record", "compare", "verify").forEach { mode ->
            systemProperty("roborazzi.test.$mode", providers.gradleProperty("roborazzi.test.$mode").getOrElse("false"))
        }
        jvmArgs(unit.jvmArgs.orEmpty())
        jvmArgumentProviders.addAll(unit.jvmArgumentProviders)
        maxHeapSize = unit.maxHeapSize
        workingDir = unit.workingDir
        include("**/ui/**", "**/CalibrationCameraActivityTest*")
        dependsOn(setup)
    }
    unit.exclude("**/ui/**", "**/CalibrationCameraActivityTest*")
}
