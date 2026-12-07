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
    maxHeapSize = "2g"
    testLogging { events("failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
