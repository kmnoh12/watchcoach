plugins {
    id("com.android.application")
    kotlin("android")
}

// -PstoreBuild=true: a Play Store build without self-update (see updates/build.gradle.kts).
val storeBuild = providers.gradleProperty("storeBuild").orNull == "true"

android {
    // Personal build: the release-time lintVital pass adds minutes and catches nothing the tests do not.
    lint { checkReleaseBuilds = false }
    namespace = "dev.kyungmin.watchcoach.wear"
    compileSdk = 35
    if (storeBuild) bundle {
        // The phone can select a language that differs from the watch's system language.
        language { enableSplit = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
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
        create("ota") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    defaultConfig {
        // Must stay the package the installed apps already have; a different id is a separate app with no data and no OTA path.
        applicationId = "dev.kyungmin.kcoach"
        // The store listing has its own permanent id, so it installs beside the OTA build.
        if (storeBuild) applicationId = "app.watchcoach.android"
        // The everyday OTA build sits beside the store build: inverted icon and its own name tell them apart.
        manifestPlaceholders["appIcon"] = if (storeBuild) "@mipmap/ic_launcher" else "@mipmap/ic_launcher_dev"
        manifestPlaceholders["appIconRound"] = if (storeBuild) "@mipmap/ic_launcher_round" else "@mipmap/ic_launcher_dev_round"
        manifestPlaceholders["appLabel"] = if (storeBuild) "@string/app_name" else "워치코치 개발판"
        minSdk = 30
        targetSdk = 35
        versionCode = 87
        versionName = "0.2.51"
        // Play shares one version space across both devices: the store build uses its own band per device
        // (phone 1xx, watch 2xx - a watch is served the highest code it can run). The OTA counter is untouched.
        if (storeBuild) versionCode = 200_000_000 + versionCode!!
        buildConfigField("boolean", "STORE_BUILD", storeBuild.toString())
        buildConfigField(
            "String",
            "UPDATE_MANIFEST_URL",
            if (storeBuild) "\"\"" else "\"https://github.com/kmnoh12/watchcoach/releases/latest/download/update-watch.json\"",
        )
    }
}

androidComponents {
    onVariants { variant ->
        val channel = if (storeBuild) "store" else "self"
        variant.sources.manifests.addStaticManifestFile("src/$channel/AndroidManifest.xml")
    }
}

dependencies {
    implementation(project(":updates"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.wear:wear-ongoing:1.0.0")
    implementation("androidx.wear:wear-remote-interactions:1.1.0")
    // Remote launch calls use Guava's ListenableFuture.
    implementation("com.google.guava:guava:32.0.1-android")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
}
