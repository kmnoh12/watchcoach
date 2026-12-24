plugins {
    id("com.android.library")
    kotlin("android")
}
// -PstoreBuild=true: a build for the Play Store, which forbids apps that update themselves. It compiles src/store
// (empty stand-ins) instead of src/self (download and install) and contributes nothing to the manifest.
val storeBuild = providers.gradleProperty("storeBuild").orNull == "true"
android {
    namespace = "dev.kyungmin.watchcoach.updates"
    compileSdk = 35
    defaultConfig { minSdk = 29; consumerProguardFiles("consumer-rules.pro") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    sourceSets.getByName("main") {
        if (storeBuild) manifest.srcFile("src/store/AndroidManifest.xml")
        java.srcDir(if (storeBuild) "src/store/kotlin" else "src/self/kotlin")
    }
}
dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    // Pinned to the project's compileSdk 35; no app-wide SDK migration for OTA.
    if (!storeBuild) implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.work:work-testing:2.10.1")
}
