package dev.kyungmin.watchcoach.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards Play Store pre-submission manifest, network-security, and foreground-service invariants
 * without disturbing active HTTPS OTA or debug workflows.
 */
class StoreManifestAuditTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val toolsNs = "http://schemas.android.com/tools"

    @Test fun mainManifestDisablesGlobalCleartextAndWiresNetworkSecurityConfig() {
        val doc = parseXml(phoneDir().resolve("src/main/AndroidManifest.xml"))
        val app = doc.getElementsByTagName("application").item(0) as Element
        assertEquals("false", app.getAttributeNS(androidNs, "usesCleartextTraffic"))
        assertEquals("@xml/network_security_config", app.getAttributeNS(androidNs, "networkSecurityConfig"))
    }

    @Test fun mainNetworkSecurityConfigBlocksAllCleartextForReleaseAndOta() {
        val doc = parseXml(phoneDir().resolve("src/main/res/xml/network_security_config.xml"))
        val baseConfigs = doc.elements("base-config")
        assertEquals(1, baseConfigs.size)
        assertEquals("false", baseConfigs.single().getAttribute("cleartextTrafficPermitted"))
        val cleartextDomains = doc.elements("domain-config")
            .filter { it.getAttribute("cleartextTrafficPermitted") == "true" }
        assertEquals("Main network_security_config must not allow cleartext domains", emptyList<Element>(), cleartextDomains)
    }

    @Test fun debugNetworkSecurityConfigLimitsCleartextToLoopbackAndEmulator() {
        val doc = parseXml(phoneDir().resolve("src/debug/res/xml/network_security_config.xml"))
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

    @Test fun storeManifestOverlayStripsSelfUpdateInstallSurface() {
        val doc = parseXml(phoneDir().resolve("src/store/AndroidManifest.xml"))
        val removedPermissions = doc.elements("uses-permission")
            .filter { it.getAttributeNS(toolsNs, "node") == "remove" }
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue("android.permission.REQUEST_INSTALL_PACKAGES" in removedPermissions)

        val removedMeta = doc.elements("meta-data")
            .filter { it.getAttributeNS(toolsNs, "node") == "remove" }
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue("dev.kyungmin.watchcoach.OTA_ROLE" in removedMeta)
        assertTrue("dev.kyungmin.kcoach.OTA_ROLE" in removedMeta)
    }

    @Test fun storeManifestRunsWorkoutServiceAsSpecialUseWithAReason() {
        val doc = parseXml(phoneDir().resolve("src/store/AndroidManifest.xml"))
        val permissions = doc.elements("uses-permission").associate {
            it.getAttributeNS(androidNs, "name") to it.getAttributeNS(toolsNs, "node")
        }
        assertEquals("remove", permissions["android.permission.FOREGROUND_SERVICE_DATA_SYNC"])
        assertEquals("", permissions["android.permission.FOREGROUND_SERVICE_SPECIAL_USE"])
        val service = doc.elements("service").single { it.getAttributeNS(androidNs, "name") == ".PhoneWorkoutService" }
        assertEquals("specialUse", service.getAttributeNS(androidNs, "foregroundServiceType"))
        val reason = service.getElementsByTagName("property").item(0) as Element
        assertEquals("android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE", reason.getAttributeNS(androidNs, "name"))
        assertTrue(reason.getAttributeNS(androidNs, "value").isNotBlank())
    }

    @Test fun onlyExpectedComponentsAreExported() {
        val doc = parseXml(phoneDir().resolve("src/main/AndroidManifest.xml"))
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
            "Only launcher/deep-link MainActivity and WearableListenerService may be exported",
            setOf(".MainActivity", ".PhoneWearListenerService"),
            exported,
        )
    }

    @Test fun foregroundServiceTypeMatchesDeclaredPermissionsAndTimeoutContract() {
        val doc = parseXml(phoneDir().resolve("src/main/AndroidManifest.xml"))
        val permissions = doc.elements("uses-permission")
            .map { it.getAttributeNS(androidNs, "name") }
            .toSet()
        assertTrue("android.permission.FOREGROUND_SERVICE" in permissions)
        assertTrue("android.permission.FOREGROUND_SERVICE_DATA_SYNC" in permissions)

        val workoutService = doc.elements("service")
            .single { it.getAttributeNS(androidNs, "name") == ".PhoneWorkoutService" }
        val fgsType = workoutService.getAttributeNS(androidNs, "foregroundServiceType")
        assertEquals("dataSync", fgsType)
        // Guard against blindly declaring health/connectedDevice on phone without the backing permissions required on API 34+.
        assertFalse("health" in fgsType && "android.permission.ACTIVITY_RECOGNITION" !in permissions &&
            "android.permission.BODY_SENSORS" !in permissions && "android.permission.HIGH_SAMPLING_RATE_SENSORS" !in permissions)
        assertFalse("connectedDevice" in fgsType && "android.permission.BLUETOOTH_CONNECT" !in permissions)

        // Android 15+ enforces a rolling 6h cap on dataSync FGS; PhoneWorkoutService must override onTimeout(Int, Int).
        val onTimeout = PhoneWorkoutService::class.java.getDeclaredMethod("onTimeout", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        assertEquals(PhoneWorkoutService::class.java, onTimeout.declaringClass)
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

    private fun phoneDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            if (File(dir, "src/main/AndroidManifest.xml").isFile && dir.name == "phone") return dir
            val child = File(dir, "phone")
            if (File(child, "src/main/AndroidManifest.xml").isFile) return child
            dir = dir.parentFile
        }
        error("Could not locate phone module directory from ${System.getProperty("user.dir")}")
    }
}
