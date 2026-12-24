// Pure JVM module: OCR / translation / parsing algorithms with no Android dependency,
// so they can be unit-tested on the desktop against the real ONNX models.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin { jvmToolchain(17) }

dependencies {
    // API only: the Android app supplies onnxruntime-android (same ai.onnxruntime classes).
    compileOnly("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // Model-backed tests are skipped unless fixtures were fetched with tools/fetch_test_models.sh
    systemProperty("quesel.fixtures", rootProject.file("core/fixtures").absolutePath)
    systemProperty("quesel.langidAsset", rootProject.file("app/src/main/assets/langid/cld3.bin").absolutePath)
    // Some tests check the app's resources (preference defaults, list values): without them as
    // inputs, a changed default would reuse a cached passing result.
    inputs.dir(rootProject.file("app/src/main/res")).withPropertyName("appRes").withPathSensitivity(PathSensitivity.RELATIVE)
    // The same holds for the app sources and manifest some tests read (SafePrefixesTest, ManifestPrivacyTest).
    inputs.files(listOf("kotlin/org/quesel/Prefs.kt", "kotlin/org/quesel/capture/Triggers.kt", "kotlin/org/quesel/AiEndpoints.kt", "AndroidManifest.xml").map { rootProject.file("app/src/main/$it") })
        .withPropertyName("appSources").withPathSensitivity(PathSensitivity.RELATIVE)
    // Fixtures are test inputs: a run after fetching or changing one must not be UP-TO-DATE.
    inputs.dir(rootProject.file("core/fixtures")).withPropertyName("fixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(rootProject.file("app/src/main/assets/langid/cld3.bin")).withPropertyName("langidAsset").withPathSensitivity(PathSensitivity.RELATIVE)
    // The ground-truth evaluation is opt-in: -Dquesel.ocrEval=true. Otherwise its tests are
    // excluded, so the normal :core:test run does not run the eval harness.
    val ocrEval = providers.systemProperty("quesel.ocrEval")
    systemProperty("quesel.ocrEval", ocrEval.getOrElse("false"))
    for (key in listOf(
        "quesel.ocrEval.configs", "quesel.ocrEval.limit", "quesel.ocrEval.screens",
        "quesel.ocrEvalOut", "quesel.ocrEval.verbose", "quesel.ocrEval.profile", "quesel.audioSample",
    )) {
        providers.systemProperty(key).orNull?.let { systemProperty(key, it) }
    }
    filter { if (!ocrEval.isPresent) excludeTestsMatching("org.quesel.core.ocr.eval.*") }
    maxHeapSize = "2g"
    // Classes share nothing. Half the cores: the OCR engine starts threads of its own.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    testLogging { events("failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
