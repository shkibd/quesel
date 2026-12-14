package org.quesel.core.privacy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The privacy promises that live in the app's manifest and backup rules (FEATURES.md, "What stays
 * on the device" and "Backup and reset"; rows in docs/PRIVACY-TESTS.md). The app module has no
 * test source set, so this reads the files; a checkout without the app module skips.
 */
class ManifestPrivacyTest {
    private val root: File? = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .take(6).firstOrNull { File(it, "app/src/main/AndroidManifest.xml").isFile }

    private fun read(path: String): String {
        assumeTrue("app module not found next to the core module", root != null)
        return File(checkNotNull(root), path).readText()
    }

    /** The opening tag of the `<application>` element, attributes included. */
    private fun applicationTag() = checkNotNull(Regex("""<application\b[^>]*>""").find(read(MANIFEST))).value

    @Test
    fun androidBackupAndDeviceTransferAreOff() {
        val app = applicationTag()
        assertTrue(app, app.contains("""android:allowBackup="false""""))
        assertTrue(app, app.contains("""android:fullBackupContent="false""""))
        assertTrue(app, app.contains("""android:dataExtractionRules="@xml/no_backup""""))
        val rules = read("app/src/main/res/xml/no_backup.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val body = checkNotNull(Regex("<$section>(.*?)</$section>", RegexOption.DOT_MATCHES_ALL).find(rules)) { "no <$section>" }
                .groupValues[1]
            for (domain in listOf("root", "file", "database", "sharedpref", "external")) {
                assertTrue("$section does not exclude $domain", body.contains("""<exclude domain="$domain" />"""))
            }
            assertFalse("$section includes something", body.contains("<include"))
        }
    }

    @Test
    fun theWebViewSendsNoMetricsAndNoSafeBrowsingChecks() {
        val manifest = read(MANIFEST)
        assertTrue(manifest.contains("""android:name="android.webkit.WebView.MetricsOptOut" android:value="true""""))
        assertTrue(manifest.contains("""android:name="android.webkit.WebView.EnableSafeBrowsing" android:value="false""""))
    }

    @Test
    fun theOnnxRuntimeTelemetryProviderIsRemoved() {
        val provider = Regex("""<provider\b[^>]*ai\.onnxruntime\.TelemetryInitializer[^>]*>""").find(read(MANIFEST))
        assertTrue("the ONNX Runtime telemetry provider is not declared for removal", provider?.value?.contains("""tools:node="remove"""") == true)
    }

    @Test
    fun onlyThePromisedPermissionsAreRequested() {
        val permissions = Regex("""<uses-permission\b[^>]*android:name="([^"]+)"""").findAll(read(MANIFEST)).map { it.groupValues[1] }.toSet()
        val promised = setOf(
            "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.POST_NOTIFICATIONS",
            // Audio capture, approved for the playback/microphone layer (Settings > Sound).
            "android.permission.RECORD_AUDIO", "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION", "android.permission.FOREGROUND_SERVICE_MICROPHONE",
        )
        assertTrue("permissions beyond FEATURES.md: ${permissions - promised}", promised.containsAll(permissions))
        assertFalse(permissions.contains("android.permission.SYSTEM_ALERT_WINDOW"))
    }

    private companion object {
        const val MANIFEST = "app/src/main/AndroidManifest.xml"
    }
}
