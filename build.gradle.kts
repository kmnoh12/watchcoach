plugins {
    id("com.android.application") version "8.9.1" apply false
    id("com.android.library") version "8.9.1" apply false
    kotlin("android") version "2.1.10" apply false
    kotlin("jvm") version "2.1.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.10" apply false
    id("io.github.takahirom.roborazzi") version "1.32.0" apply false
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
