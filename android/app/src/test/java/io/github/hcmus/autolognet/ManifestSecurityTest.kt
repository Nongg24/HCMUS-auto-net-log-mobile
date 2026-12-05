package io.github.hcmus.autolognet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ManifestSecurityTest {

    private fun loadManifestXml(): Element {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        )
        val manifestFile = candidates.firstOrNull { it.isFile }
            ?: error("AndroidManifest.xml not found in ${candidates.map { it.absolutePath }}")
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(manifestFile)
        return doc.documentElement
    }

    @Test
    fun manifestDeclaresZeroLocationPermissionsAndRequiredComponents() {
        val rawText = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).first { it.isFile }.readText()

        assertFalse(rawText.contains("ACCESS_FINE_LOCATION"))
        assertFalse(rawText.contains("ACCESS_COARSE_LOCATION"))
        assertFalse(rawText.contains("ACCESS_BACKGROUND_LOCATION"))

        val root = loadManifestXml()
        val androidNs = "http://schemas.android.com/apk/res/android"
        val app = root.getElementsByTagName("application").item(0) as Element
        assertEquals("true", app.getAttributeNS(androidNs, "usesCleartextTraffic"))

        val services = (0 until app.getElementsByTagName("service").length)
            .map { app.getElementsByTagName("service").item(it) as Element }

        val watchService = services.firstOrNull {
            it.getAttributeNS(androidNs, "name").endsWith("WifiWatchService")
        }
        assertNotNull("WifiWatchService missing in AndroidManifest.xml", watchService)
        assertEquals("specialUse", watchService!!.getAttributeNS(androidNs, "foregroundServiceType"))
        val watchProps = (0 until watchService.getElementsByTagName("property").length)
            .map { watchService.getElementsByTagName("property").item(it) as Element }
        assertTrue(
            watchProps.any {
                it.getAttributeNS(androidNs, "name") == "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
            }
        )

        val tileService = services.firstOrNull {
            it.getAttributeNS(androidNs, "name").endsWith("PortalTileService")
        }
        assertNotNull("PortalTileService missing in AndroidManifest.xml", tileService)
        assertEquals(
            "android.permission.BIND_QUICK_SETTINGS_TILE",
            tileService!!.getAttributeNS(androidNs, "permission")
        )
        assertTrue(rawText.contains("android.service.quicksettings.action.QS_TILE"))

        val receivers = (0 until app.getElementsByTagName("receiver").length)
            .map { app.getElementsByTagName("receiver").item(it) as Element }
        val bootReceiver = receivers.firstOrNull {
            it.getAttributeNS(androidNs, "name").endsWith("BootReceiver")
        }
        assertNotNull("BootReceiver missing in AndroidManifest.xml", bootReceiver)
        assertTrue(rawText.contains("android.intent.action.BOOT_COMPLETED"))
    }
}
