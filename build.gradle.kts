plugins {
    id("com.android.application") version "8.9.1" apply false
    id("com.android.library") version "8.9.1" apply false
    kotlin("android") version "2.1.10" apply false
    kotlin("jvm") version "2.1.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.10" apply false
    id("io.github.takahirom.roborazzi") version "1.32.0" apply false
}

// 스토어판 업로드 키: 저장소 밖 설정 파일이나 환경변수에서만 읽는다. 형식은 docs/STORE_BUILD.md.
val uploadSigningFile = file(System.getenv("WATCHCOACH_SIGNING_PROPERTIES")
    ?: "${System.getProperty("user.home")}/.watchcoach/upload-signing.properties")
val readUploadSigning = providers.gradleProperty("storeBuild").orNull == "true" &&
    providers.gradleProperty("unsignedStoreBuild").orNull != "true"
val uploadSigning: Map<String, String> = if (readUploadSigning) {
    val saved = java.util.Properties().apply {
        if (uploadSigningFile.isFile) uploadSigningFile.reader().use { load(it) }
    }
    mapOf(
        "storeFile" to "WATCHCOACH_UPLOAD_STORE_FILE",
        "storePassword" to "WATCHCOACH_UPLOAD_STORE_PASSWORD",
        "keyAlias" to "WATCHCOACH_UPLOAD_KEY_ALIAS",
        "keyPassword" to "WATCHCOACH_UPLOAD_KEY_PASSWORD",
    ).mapNotNull { (name, variable) ->
        (System.getenv(variable) ?: saved.getProperty(name))?.takeIf { it.isNotBlank() }?.let { name to it }
    }.toMap()
} else emptyMap()
extra["uploadSigning"] = uploadSigning

// 키 없이 스토어 release를 만들면 서명 안 된 파일이 조용히 나온다. 확인용 빌드는 -PunsignedStoreBuild=true.
gradle.taskGraph.whenReady {
    if (providers.gradleProperty("storeBuild").orNull != "true") return@whenReady
    if (providers.gradleProperty("unsignedStoreBuild").orNull == "true") return@whenReady
    val packaging = Regex(""":(phone|wear):(package|sign)Release(Bundle)?""")
    if (allTasks.none { packaging.matches(it.path) }) return@whenReady
    val missing = listOf("storeFile", "storePassword", "keyAlias", "keyPassword") - uploadSigning.keys
    if (missing.isNotEmpty())
        throw GradleException("스토어판 업로드 키 설정이 없어: ${missing.joinToString()}. ${uploadSigningFile} 또는 " +
            "WATCHCOACH_UPLOAD_* 환경변수를 채워 (docs/STORE_BUILD.md). 서명 없는 확인용 빌드만 -PunsignedStoreBuild=true.")
    if (!file(uploadSigning.getValue("storeFile")).isFile)
        throw GradleException("업로드 keystore 파일이 없어: ${uploadSigning.getValue("storeFile")} (절대 경로로 적어)")
}

// 경민 규칙 2026-12-26: 전체 테스트·lint 금지. tools/check_changed.py가 고른 테스트만 실행한다.
// 경민이 직접 전체 테스트를 시켰을 때만 -PkyungminAskedFullTest 를 붙인다.
gradle.taskGraph.whenReady {
    if (providers.gradleProperty("kyungminAskedFullTest").isPresent) return@whenReady
    val words = gradle.startParameter.taskNames
    val picked = mutableMapOf<String, MutableList<String>>()
    var task = ""
    var i = 0
    while (i < words.size) {
        val w = words[i]
        if (w == "--tests") {
            picked.getOrPut(task) { mutableListOf() }.add(words.getOrElse(i + 1) { "" })
            i++
        } else if (w.startsWith("--tests=")) {
            picked.getOrPut(task) { mutableListOf() }.add(w.removePrefix("--tests="))
        } else if (!w.startsWith("-")) task = w
        i++
    }
    val whole = allTasks.filterIsInstance<org.gradle.api.tasks.testing.Test>().map { it.path }.filter { it !in picked }
    val exact = Regex("""(\*|[\w.]+\.|\*\.)?\w+Test(\..+)?""")
    val broad = picked.values.flatten().filterNot { exact.matches(it) }
    val lint = words.filter { it.substringAfterLast(':').startsWith("lint") }
    if (whole.isNotEmpty() || broad.isNotEmpty() || lint.isNotEmpty() || picked.values.sumOf { it.size } > 20)
        throw GradleException("거부: 전체 테스트·lint 금지. python3 tools/check_changed.py 를 써. $whole $broad $lint")
}
