import java.security.MessageDigest
import java.util.Properties

// Quesel OCR (third_party/quesel-ocr): the C++17 OCR engine on ncnn. This script downloads its pinned
// dependency source releases (opencv-mobile 4.14.0, leptonica 1.87.0, tesseract 5.5.1),
// builds them statically with buildNcnn's NDK, compiles the engine and links Quesel's JNI shim
// into libquesel_ocr.so per ABI (third_party/quesel-ocr-jni/build_android.sh). The engine links
// the same libncnn.so as the rest of the app, so OpenMP has one runtime in the process.
val ocrOcvZip = "opencv-mobile-4.14.0.zip"
val ocrOcvSha = "719525107ab77b23be17eeb112a4f0a24d70ffdde77811d2bab6ae137266c183"
val ocrLeptTar = "leptonica-1.87.0.tar.gz"
val ocrLeptSha = "c73363397f96eb1295602bf44d708a994ad42046c791bf03ea0505d829bdb6a7"
val ocrTessTar = "tesseract-5.5.1.tar.gz"
val ocrTessSha = "a7a3f2a7420cb6a6a94d80c24163e183cf1d2f1bed2df3bbc397c81808a57237"
val ocrAbis = listOf("arm64-v8a", "x86_64")
val ocrNdkRevision = "30.0.16248370"
val ocrSourceDir = layout.buildDirectory.dir("quesel-ocr/sources")
val ocrJniDir = layout.buildDirectory.dir("quesel-ocr/jniLibs")
val ocrWorkDir = layout.buildDirectory.dir("quesel-ocr/work")
val ocrBuildScript = rootProject.file("third_party/quesel-ocr-jni/build_android.sh")

fun ocrSha256(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
    f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
    md.digest().joinToString("") { "%02x".format(it) }
}

fun ocrFindNdk(project: Project): File? {
    (project.findProperty("quesel.ndkDir") as String?)?.let { return project.file(it) }
    System.getenv("ANDROID_NDK_HOME")?.let { return project.file(it) }
    val props = project.rootProject.file("local.properties")
    val sdk = (if (props.isFile) {
        val p = Properties().apply { props.inputStream().use { load(it) } }
        p.getProperty("sdk.dir")?.let { project.file(it) }
    } else null)
        ?: listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").firstNotNullOfOrNull { System.getenv(it) }?.let { project.file(it) }
        ?: File(System.getProperty("user.home"), "Android/Sdk").takeIf { it.isDirectory }
    if (sdk == null) return null
    return File(sdk, "ndk").listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }
        ?.firstOrNull { dir ->
            File(dir, "source.properties").takeIf { it.isFile }?.readLines()
                ?.firstOrNull { it.startsWith("Pkg.Revision") }?.substringAfter("=")?.trim() == ocrNdkRevision
        }
}

val fetchQueselOcrSources = tasks.register("fetchQueselOcrSources") {
    val sources = listOf(
        Triple(ocrOcvZip, "https://github.com/nihui/opencv-mobile/releases/download/v38/$ocrOcvZip", ocrOcvSha),
        Triple(ocrLeptTar, "https://github.com/DanBloomberg/leptonica/releases/download/1.87.0/$ocrLeptTar", ocrLeptSha),
        Triple(ocrTessTar, "https://github.com/tesseract-ocr/tesseract/archive/refs/tags/5.5.1.tar.gz", ocrTessSha),
    )
    inputs.property("pins", sources.associate { it.first to it.third })
    outputs.files(sources.map { layout.buildDirectory.file("quesel-ocr/sources/${it.first}") })
    doLast {
        val outDir = ocrSourceDir.get().asFile
        outDir.mkdirs()
        for ((name, url, sha) in sources) {
            val f = File(outDir, name)
            if (!f.exists() || ocrSha256(f) != sha) {
                f.delete()
                uri(url).toURL().openStream().use { i -> f.outputStream().use { i.copyTo(it) } }
                check(ocrSha256(f) == sha) { "$name does not match its pinned SHA-256" }
                logger.lifecycle("quesel-ocr: fetched $name")
            }
        }
    }
}

val buildQueselOcr = tasks.register("buildQueselOcr") {
    dependsOn(fetchQueselOcrSources, tasks.named("buildNcnn"))
    inputs.dir(layout.buildDirectory.dir("ncnn/jniLibs"))
    inputs.dir(rootProject.file("third_party/quesel-ocr"))
    inputs.dir(rootProject.file("third_party/quesel-ocr-jni"))
    inputs.dir(rootProject.file("third_party/ncnn/patches"))
    inputs.dir(rootProject.file("tools/jni"))
    inputs.file(ocrBuildScript)
    inputs.files(listOf(
        layout.buildDirectory.file("quesel-ocr/sources/$ocrOcvZip"),
        layout.buildDirectory.file("quesel-ocr/sources/$ocrLeptTar"),
        layout.buildDirectory.file("quesel-ocr/sources/$ocrTessTar"),
    ))
    inputs.file(layout.buildDirectory.file("ncnn/ncnn-20261020-full-source.zip"))
    inputs.property("abis", ocrAbis)
    inputs.property("ndkRevision", ocrNdkRevision)
    outputs.dir(ocrJniDir)
    doLast {
        val ndk = ocrFindNdk(project) ?: error(
            "Android NDK $ocrNdkRevision not found: set quesel.ndkDir or ANDROID_NDK_HOME, " +
                "or install it under the Android SDK's ndk directory")
        val outDir = ocrJniDir.get().asFile
        outDir.deleteRecursively()
        val started = System.nanoTime()
        val cmd = listOf(
            ocrBuildScript.absolutePath,
            "--sources", ocrSourceDir.get().asFile.absolutePath,
            "--ncnn-zip", layout.buildDirectory.file("ncnn/ncnn-20261020-full-source.zip").get().asFile.absolutePath,
            "--ncnn-lib", layout.buildDirectory.dir("ncnn/jniLibs").get().asFile.absolutePath,
            "--ncnn-patches", rootProject.file("third_party/ncnn/patches").absolutePath,
            "--ndk", ndk.absolutePath,
            "--out", outDir.absolutePath,
            "--work", ocrWorkDir.get().asFile.absolutePath,
            "--abis", ocrAbis.joinToString(","))
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        proc.inputStream.bufferedReader().forEachLine { logger.lifecycle(it) }
        val code = proc.waitFor()
        check(code == 0) { "Quesel OCR build failed (exit $code); see the messages above" }
        logger.lifecycle("Quesel OCR build took ${"%.1f".format((System.nanoTime() - started) / 1e9)} s")
    }
}
tasks.named("preBuild") { dependsOn(buildQueselOcr) }
