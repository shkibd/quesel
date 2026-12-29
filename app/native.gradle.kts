import java.security.MessageDigest
import java.util.Properties

// Text recognition engine: ncnn (Tencent, BSD-3-Clause), built from the official 20261020
// source release with Quesel's patches in third_party/ncnn/patches/ (see the README there).
// The patches add a fused-activation epilogue used by the bundled .param rewrites and fix an
// ARM big.LITTLE option bug; stock ncnn rejects the rewrites' marker layer on purpose. This
// script downloads the source zip, verifies its pinned SHA-256, and runs third_party/ncnn/
// build.sh with the NDK for each ABI. The app calls ncnn through Quesel's JNI shim
// (third_party/ncnn/jni/quesel_ncnn_jni.cpp), built into libquesel_ncnn.so by that script.
val ncnnVersion = "20261020"
val ncnnSourceZipSha256 = "699d9acc67489eee0993a551ca1ebc247bbf0f4e33babe1dec810e6a9a52b988"
val ncnnNdkRevision = "30.0.16248370"
val ncnnAbis = listOf("arm64-v8a", "x86_64")
val ncnnJniDir = layout.buildDirectory.dir("ncnn/jniLibs")
val ncnnSourceZip = layout.buildDirectory.file("ncnn/ncnn-$ncnnVersion-full-source.zip")
val ncnnPatches = rootProject.file("third_party/ncnn/patches")
val ncnnBuildScript = rootProject.file("third_party/ncnn/build.sh")

val fetchNcnnSource = tasks.register("fetchNcnnSource") {
    val zip = ncnnSourceZip.get().asFile
    inputs.property("sha256", ncnnSourceZipSha256)
    outputs.file(zip)
    doLast {
        if (!zip.exists() || sha256(zip) != ncnnSourceZipSha256) {
            zip.parentFile.mkdirs()
            val name = "ncnn-$ncnnVersion-full-source.zip"
            uri("https://github.com/Tencent/ncnn/releases/download/$ncnnVersion/$name").toURL().openStream().use { i ->
                zip.outputStream().use { i.copyTo(it) } }
            check(sha256(zip) == ncnnSourceZipSha256) { "ncnn source download does not match its pinned SHA-256" }
        }
    }
}

/** Pkg.Revision of an NDK directory, or null when it is not an NDK. */
fun Project.ndkRevision(dir: File): String? =
    File(dir, "source.properties").takeIf { it.isFile }?.readLines()
        ?.firstOrNull { it.startsWith("Pkg.Revision") }?.substringAfter("=")?.trim()

/** The configured Android SDK, in the same order where the Android plugin finds it. */
fun Project.sdkDirectory(): File? {
    val props = rootProject.file("local.properties")
    if (props.isFile) {
        val p = Properties().apply { props.inputStream().use { load(it) } }
        p.getProperty("sdk.dir")?.let { return file(it) }
    }
    for (key in listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")) System.getenv(key)?.let { return file(it) }
    return File(System.getProperty("user.home"), "Android/Sdk").takeIf { it.isDirectory }
}

/** The NDK: an explicit override first, then the SDK's `ndk` directory with the pinned revision. */
fun Project.findNdk(): File? {
    (findProperty("quesel.ndkDir") as String?)?.let { return file(it) }
    System.getenv("ANDROID_NDK_HOME")?.let { return file(it) }
    val sdk = sdkDirectory() ?: return null
    return File(sdk, "ndk").listFiles()
        ?.filter { it.isDirectory }
        ?.sortedBy { it.name }
        ?.firstOrNull { ndkRevision(it) == ncnnNdkRevision }
}

val buildNcnn = tasks.register("buildNcnn") {
    val out = ncnnJniDir
    dependsOn(fetchNcnnSource)
    inputs.file(ncnnBuildScript)
    inputs.file(rootProject.file("third_party/ncnn/build-jni.sh"))
    inputs.dir(ncnnPatches)
    inputs.dir(rootProject.file("third_party/ncnn/jni"))
    inputs.dir(rootProject.file("tools/jni")) // the shared JNI string helpers both shims include
    inputs.file(ncnnSourceZip)
    inputs.property("abis", ncnnAbis)
    inputs.property("ndkRevision", ncnnNdkRevision)
    outputs.dir(out)
    doLast {
        val ndk = project.findNdk() ?: error(
            "Android NDK $ncnnNdkRevision not found: set quesel.ndkDir or ANDROID_NDK_HOME, " +
                "or install it under the Android SDK's ndk directory")
        check(project.ndkRevision(ndk) == ncnnNdkRevision) {
            "NDK at ${ndk.path} has Pkg.Revision=${project.ndkRevision(ndk)}, expected $ncnnNdkRevision"
        }
        val outDir = out.get().asFile
        outDir.deleteRecursively()
        val started = System.nanoTime()
        val cmd = listOf(
            ncnnBuildScript.absolutePath, "--zip", ncnnSourceZip.get().asFile.absolutePath,
            "--patches", ncnnPatches.absolutePath, "--ndk", ndk.absolutePath,
            "--out", outDir.absolutePath, "--abis", ncnnAbis.joinToString(","))
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        proc.inputStream.bufferedReader().forEachLine { logger.lifecycle(it) }
        val code = proc.waitFor()
        check(code == 0) { "ncnn build failed (exit $code); see the messages above" }
        logger.lifecycle("ncnn build took ${"%.1f".format((System.nanoTime() - started) / 1e9)} s")
    }
}
fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
    f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
    md.digest().joinToString("") { "%02x".format(it) }
}
// The fused-activation .param rewrites in src/main/assets/ncnn-lat/ are tied to the exact
// .param they replace: the index pins both hashes, and this check refuses a build where the
// model catalogue moved on or an asset was edited after indexing.
val checkNcnnLat = tasks.register("checkNcnnLat") {
    val assets = layout.projectDirectory.dir("src/main/assets")
    inputs.dir(assets.dir("ncnn-lat"))
    inputs.file(assets.file("models.json"))
    doLast {
        val dir = assets.dir("ncnn-lat").asFile
        val index = groovy.json.JsonSlurper().parse(dir.resolve("index.json")) as Map<*, *>
        val models = groovy.json.JsonSlurper().parse(assets.file("models.json").asFile) as Map<*, *>
        val packs = (models["packs"] as List<*>).associateBy { (it as Map<*, *>)["id"] as String }
        val entries = index["packs"] as List<*>
        for (raw in entries) {
            val entry = raw as Map<*, *>
            val id = entry["id"] as String
            val asset = entry["asset"] as String
            val pack = packs[id] as? Map<*, *> ?: error("ncnn-lat: $id is not in models.json")
            val param = (pack["files"] as List<*>).map { it as Map<*, *> }
                .singleOrNull { (it["name"] as String).endsWith(".param") }
                ?: error("ncnn-lat: $id has no .param file in models.json")
            check(param["sha256"] == entry["originalSha256"]) {
                "ncnn-lat: $id original hash differs from models.json; update the index"
            }
            val file = dir.resolve(asset)
            check(file.isFile) { "ncnn-lat: missing asset $asset" }
            check(sha256(file) == entry["sha256"]) { "ncnn-lat: $asset does not match its index SHA-256" }
        }
        logger.lifecycle("ncnn-lat: ${entries.size} bundled .param rewrites verified")
    }
}
// Translation engine: bergamot-translator (Mozilla's Firefox Translations engine, MPL-2.0), built
// from its pinned commit by tools/bergamot/build-android.sh with a small C API of our own
// (tools/bergamot/api). No upstream release ships an Android library. The first build clones the
// sources and compiles both ABIs, which takes a while; later builds reuse app/build/bergamot.
val bergamotDir = layout.buildDirectory.dir("bergamot")
val bergamotJniDir = layout.buildDirectory.dir("bergamot/jniLibs")
val bergamotTools = rootProject.file("tools/bergamot")
val buildBergamot = tasks.register("buildBergamot") {
    val out = bergamotJniDir
    inputs.file(File(bergamotTools, "build-android.sh"))
    inputs.dir(File(bergamotTools, "api"))
    inputs.dir(rootProject.file("tools/jni")) // the shared JNI string helpers both shims include
    inputs.dir(File(bergamotTools, "scripts"))
    inputs.dir(File(bergamotTools, "patches"))
    inputs.property("abis", ncnnAbis)
    inputs.property("ndkRevision", ncnnNdkRevision)
    outputs.dir(out)
    doLast {
        val ndk = project.findNdk() ?: error(
            "Android NDK $ncnnNdkRevision not found: set quesel.ndkDir or ANDROID_NDK_HOME, " +
                "or install it under the Android SDK's ndk directory")
        check(project.ndkRevision(ndk) == ncnnNdkRevision) {
            "NDK at ${ndk.path} has Pkg.Revision=${project.ndkRevision(ndk)}, expected $ncnnNdkRevision"
        }
        val work = bergamotDir.get().asFile
        val outDir = out.get().asFile
        outDir.deleteRecursively()
        val started = System.nanoTime()
        val pb = ProcessBuilder(listOf(File(bergamotTools, "build-android.sh").absolutePath) + ncnnAbis)
            .redirectErrorStream(true)
        pb.environment().putAll(mapOf(
            "ANDROID_NDK_ROOT" to ndk.absolutePath, "BERGAMOT_SRC" to File(work, "src").absolutePath,
            "BERGAMOT_WORK" to work.absolutePath, "BERGAMOT_LIB_OUT" to outDir.absolutePath, "BERGAMOT_CLI" to "0"))
        val proc = pb.start()
        proc.inputStream.bufferedReader().forEachLine { logger.info(it) }
        val code = proc.waitFor()
        check(code == 0) { "bergamot build failed (exit $code); rerun with --info for its output" }
        logger.lifecycle("bergamot build took ${"%.1f".format((System.nanoTime() - started) / 1e9)} s")
    }
}
tasks.named("preBuild") { dependsOn(buildNcnn, checkNcnnLat, buildBergamot) }
apply(from = "quesel-ocr.gradle.kts")
