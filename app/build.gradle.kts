plugins {
    id("com.android.application")
}

// Native engines built from source: ncnn with Quesel's patches (text recognition, see
// third_party/ncnn/README.md) and bergamot-translator (on-device translation). The downloads,
// toolchain checks and per-ABI builds live in native.gradle.kts.
apply(from = "native.gradle.kts")
val ncnnJniPath = layout.buildDirectory.dir("ncnn/jniLibs").get().asFile
// Quesel's own model host: one fixed revision, so a later upload cannot change what a build downloads.
// To publish new models, upload them, then set the new commit, the SHA-256 of its
// MANIFEST.tsv and the sum of the sizes listed in it.
val ocr6tBaseUrl = "https://huggingface.co/shkibd/quesel-models/resolve/bcda72926bf68c9f7392f2e3e7235816a58f949f/"
val ocr6tManifestSha256 = "624494c4f0b706a2c9254c2ee9f81790e9cbfde05958d945827d8e18fdf243fe"
val ocr6tSetBytes = 240_551_339L

android {
    namespace = "org.quesel"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.quesel"
        minSdk = 30 // AccessibilityService.takeScreenshot() needs Android 11
        targetSdk = 36
        versionCode = 6
        versionName = "0.1.3"
        // 64-bit only: also filters native libraries that dependencies ship for other ABIs.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        buildConfigField("String", "OCR6T_BASE_URL", "\"$ocr6tBaseUrl\"")
        buildConfigField("String", "OCR6T_MANIFEST_SHA256", "\"$ocr6tManifestSha256\"")
        buildConfigField("long", "OCR6T_SET_BYTES", "${ocr6tSetBytes}L")
    }

    // No Google Play dependency-metadata blob (encrypted, unauditable) in the APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    signingConfigs {
        // Release signing from Gradle properties (e.g. ~/.gradle/gradle.properties, outside the
        // repository) or the environment; without them release builds stay unsigned.
        fun cfg(prop: String, env: String) = (findProperty(prop) as String?) ?: System.getenv(env)
        val ks = cfg("quesel.keystore", "QUESEL_KEYSTORE")
        if (ks != null) create("release") {
            storeFile = file(ks)
            storePassword = cfg("quesel.keystore.password", "QUESEL_KEYSTORE_PASSWORD")
            keyAlias = cfg("quesel.key.alias", "QUESEL_KEY_ALIAS")
            keyPassword = cfg("quesel.key.password", "QUESEL_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            // Debug-only extras such as the ORT x86_64 lib for the emulator are not in release.
            buildConfigField("boolean", "TEST_HOOKS", "false")
        }
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "TEST_HOOKS", "true")
        }
        // Timing tests: compiled like release (R8, not debuggable, so ART runs Kotlin at release
        // speed) but with the debug key, package and adb test hooks. Never distributed.
        create("bench") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "TEST_HOOKS", "true")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    // The UI is English-only: drop the libraries' translations (~0.4 MB).
    androidResources { localeFilters += setOf("en") }

    sourceSets.getByName("main").jniLibs.srcDir(ncnnJniPath)
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("ocr6t/jniLibs").get().asFile)
    // Firefox Translations engine (bergamot-translator, MPL-2.0), built from pinned sources by
    // native.gradle.kts: no upstream release ships an Android library.
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("bergamot/jniLibs").get().asFile)

    packaging {
        jniLibs {
            // Stored uncompressed and 16 KB-aligned: Android maps them straight from the APK and
            // keeps no extracted copy. Measured 2026-12-10 (arm64 bench build): the APK grows from
            // 8.4 to 15.7 MB, the installed size drops from about 20.6 to 15.7 MB.
            useLegacyPackaging = false
            // ONNX Runtime's 26-45 MB engine is NOT shipped: it is downloaded on demand
            // (hash-pinned) only when the user enables local OCR / translation.
            // Only the ~100 KB JNI bridge stays in the APK.
            excludes += "**/libonnxruntime.so"
        }
        resources {
            excludes += setOf("META-INF/*.version", "META-INF/**/LICENSE*", "kotlin/**", "DebugProbesKt.bin")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        // Lint errors fail the build (warnings do not): it catches what the Kotlin compile cannot,
        // such as attributes that do not exist on a view.
        abortOnError = true
        // User-visible text lives in res/values/strings*.xml so it can be translated.
        error += "HardcodedText"
    }
}

dependencies {
    implementation(project(":core"))
    // Material 3 for Views (pulls AppCompat); no Compose runtime.
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.preference:preference:1.2.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
