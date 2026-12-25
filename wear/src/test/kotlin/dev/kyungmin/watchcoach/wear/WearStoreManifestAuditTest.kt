package dev.kyungmin.watchcoach.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards Wear OS Play Store pre-submission manifest, network-security, exported component,
 * foreground-service, and permission invariants without disturbing HTTPS OTA or debug workflows.
 */
class WearStoreManifestAuditTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val toolsNs = "http://schemas.android.com/tools"

    @Test fun mainManifestDisablesGlobalCleartextAndWiresNetworkSecurityConfig() {
        val doc = parseXml(wearDir().resolve("src/main/AndroidManifest.xml"))
        val app = doc.getElementsByTagName("application").item(0) as Element
        assertEquals("false", app.getAttributeNS(androidNs, "usesCleartextTraffic"))
        assertEquals("@xml/network_security_config", app.getAttributeNS(androidNs, "networkSecurityConfig"))
    }

    @Test fun mainNetworkSecurityConfigBlocksAllCleartextForReleaseAndOta() {
        val doc = parseXml(wearDir().resolve("src/main/res/xml/network_security_config.xml"))
        val baseConfigs = doc.elements("base-config")
        assertEquals(1, baseConfigs.size)
        assertEquals("false", baseConfigs.single().getAttribute("cleartextTrafficPermitted"))
        val cleartextDomains = doc.elements("domain-config")
            .filter { it.getAttribute("cleartextTrafficPermitted") == "true" }
        assertEquals("Main network_security_config must not allow cleartext domains", emptyList<Element>(), cleartextDomains)
    }

    @Test fun debugNetworkSecurityConfigLimitsCleartextToLoopbackAndEmulator() {
        val doc = parseXml(wearDir().resolve("src/debug/res/xml/network_security_config.xml"))
        val baseConfigs = doc.elements("base-config")
        assertEquals(1, baseConfigs.size)
        assertEquals("false", baseConfigs.single().getAttribute("cleartextTrafficPermitted"))

        val allowed = doc.elements("domain-config")
            .filter { it.getAttribute("cleartextTrafficPermitted") == "true" }
            .flatMap { cfg ->
                (0 until cfg.childNodes.length)
                    .mapNotNull { cfg.childNodes.item(it) as? Element }
                    .filter { it.tagName == "domain" }
                    .map { it.textContent.trim() }
            }
            .toSet()
        assertEquals(setOf("localhost", "127.0.0.1", "10.0.2.2"), allowed)
    }

    @Test fun storeManifestOverlayStripsSelfUpdateSurfaceAndKeepsPostNotifications() {
        val doc = parseXml(wearDir().resolve("src/store/AndroidManifest.xml"))
        val removedPermissions = doc.elements("uses-permission")
            .filter { it.getAttributeNS(toolsNs, "node") == "remove" }
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue("android.permission.REQUEST_INSTALL_PACKAGES" in removedPermissions)

        val addedPermissions = doc.elements("uses-permission")
            .filter { it.getAttributeNS(toolsNs, "node").isEmpty() }
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue("android.permission.POST_NOTIFICATIONS" in addedPermissions)

        val removedMeta = doc.elements("meta-data")
            .filter { it.getAttributeNS(toolsNs, "node") == "remove" }
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue("dev.kyungmin.watchcoach.OTA_ROLE" in removedMeta)
        assertTrue("dev.kyungmin.kcoach.OTA_ROLE" in removedMeta)

        val removedProviders = doc.elements("provider")
            .filter { it.getAttributeNS(toolsNs, "node") == "remove" }
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue("androidx.core.content.FileProvider" in removedProviders)
    }

    @Test fun onlyExpectedComponentsAreExported() {
        val doc = parseXml(wearDir().resolve("src/main/AndroidManifest.xml"))
        val componentTags = listOf("activity", "service", "receiver", "provider")
        val exported = mutableSetOf<String>()
        for (tag in componentTags) {
            for (el in doc.elements(tag)) {
                val name = el.getAttributeNS(androidNs, "name")
                val exp = el.getAttributeNS(androidNs, "exported")
                assertTrue("$tag $name must explicitly declare android:exported", exp == "true" || exp == "false")
                if (exp == "true") exported += name
            }
        }
        assertEquals(
            "Only launcher MainActivity and WearableListenerService may be exported",
            setOf(".MainActivity", ".WearCommandService"),
            exported,
        )
    }

    @Test fun foregroundServicesDeclareOnlyHealthTypeAndMatchingPermissions() {
        val doc = parseXml(wearDir().resolve("src/main/AndroidManifest.xml"))
        val permissions = doc.elements("uses-permission")
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()

        assertTrue("android.permission.FOREGROUND_SERVICE" in permissions)
        assertTrue("android.permission.FOREGROUND_SERVICE_HEALTH" in permissions)
        assertTrue("android.permission.HIGH_SAMPLING_RATE_SENSORS" in permissions)
        assertTrue("android.permission.BODY_SENSORS" in permissions)
        assertFalse(
            "Wear main manifest should not declare unused FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC" in permissions,
        )
        assertFalse(
            "Wear main manifest should not declare unused ACTIVITY_RECOGNITION",
            "android.permission.ACTIVITY_RECOGNITION" in permissions,
        )

        val servicesByName = doc.elements("service")
            .associateBy { it.getAttributeNS(androidNs, "name") }
        assertEquals("health", servicesByName.getValue(".WearWorkoutService").getAttributeNS(androidNs, "foregroundServiceType"))
        assertEquals("health", servicesByName.getValue(".ProbeService").getAttributeNS(androidNs, "foregroundServiceType"))

        for ((name, el) in servicesByName) {
            val fgsType = el.getAttributeNS(androidNs, "foregroundServiceType")
            assertFalse("Service $name must not declare dataSync FGS type", "dataSync" in fgsType)
        }
    }

    @Test fun defaultOtaManifestUrlStaysHttps() {
        if (BuildConfig.UPDATE_MANIFEST_URL.isNotEmpty()) {
            assertTrue(
                "OTA manifest URL must remain HTTPS so cleartext restriction never breaks OTA",
                BuildConfig.UPDATE_MANIFEST_URL.startsWith("https://"),
            )
        }
    }

    private fun Document.elements(tag: String): List<Element> {
        val list = getElementsByTagName(tag)
        return (0 until list.length).map { list.item(it) as Element }
    }

    private fun parseXml(file: File): Document {
        assertTrue("Expected XML file: ${file.path}", file.isFile)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(file)
    }

    private fun wearDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            if (File(dir, "src/main/AndroidManifest.xml").isFile && dir.name == "wear") return dir
            val child = File(dir, "wear")
            if (File(child, "src/main/AndroidManifest.xml").isFile) return child
            dir = dir.parentFile
        }
        error("Could not locate wear module directory from ${System.getProperty("user.dir")}")
    }
}
