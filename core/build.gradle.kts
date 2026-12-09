// Pure JVM module: OCR / translation / parsing algorithms with no Android dependency,
// so they can be unit-tested on the desktop against the real ONNX models.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin { jvmToolchain(17) }

dependencies {
    // API only: the Android app supplies onnxruntime-android (same ai.onnxruntime classes).
    compileOnly("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    // ncnn through JNA: the app supplies the Android AAR, desktop tools the JAR.
    compileOnly("net.java.dev.jna:jna:5.17.0")
    testImplementation("net.java.dev.jna:jna:5.17.0")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // Model-backed tests are skipped unless fixtures were fetched with tools/fetch_test_models.sh
    systemProperty("quesel.fixtures", rootProject.file("core/fixtures").absolutePath)
    // The ground-truth evaluation is opt-in: -Dquesel.ocrEval=true. Otherwise its tests are
    // excluded, so the normal :core:test run does not run the eval harness.
    val ocrEval = providers.systemProperty("quesel.ocrEval")
    systemProperty("quesel.ocrEval", ocrEval.getOrElse("false"))
    for (key in listOf(
        "quesel.ocrEval.configs", "quesel.ocrEval.limit", "quesel.ocrEval.screens",
        "quesel.ocrEvalOut", "quesel.ocrEval.verbose", "quesel.ocrEval.profile",
    )) {
        providers.systemProperty(key).orNull?.let { systemProperty(key, it) }
    }
    filter { if (!ocrEval.isPresent) excludeTestsMatching("org.quesel.core.ocr.eval.*") }
    maxHeapSize = "2g"
    testLogging { events("failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
