package com.silverbp.android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Regression checks for the OS-enforced boundaries, independent of runtime mocks. */
class PlatformSecurityPolicyTest {
    private fun elements(file: String, tag: String): List<Element> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/$file"))
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test fun `privileged notification actions and provider cannot be launched externally`() {
        val activities = elements("AndroidManifest.xml", "activity")
        assertEquals("false", activities.single { it.getAttribute("android:name") == ".NotificationActivity" }
            .getAttribute("android:exported"))
        assertEquals(setOf(".MainActivity", ".health.PermissionsRationaleActivity"),
            activities.filter { it.getAttribute("android:exported") == "true" }
                .map { it.getAttribute("android:name") }.toSet())
        val provider = elements("AndroidManifest.xml", "provider").single()
        assertEquals(".reporting.ShareFileProvider", provider.getAttribute("android:name"))
        assertEquals("false", provider.getAttribute("android:exported"))
        assertEquals("true", provider.getAttribute("android:grantUriPermissions"))
        val paths = elements("res/xml/file_paths.xml", "paths").single()
        val children = (0 until paths.childNodes.length).mapNotNull { paths.childNodes.item(it) as? Element }
        assertEquals(1, children.size)
        assertEquals("cache-path", children.single().tagName)
        assertEquals("reports/", children.single().getAttribute("path"))
    }

    @Test fun `production transport denies cleartext and user installed certificate authorities`() {
        val application = elements("AndroidManifest.xml", "application").single()
        assertEquals("false", application.getAttribute("android:usesCleartextTraffic"))
        assertEquals("@xml/network_security_config", application.getAttribute("android:networkSecurityConfig"))
        val base = elements("res/xml/network_security_config.xml", "base-config").single()
        assertEquals("false", base.getAttribute("cleartextTrafficPermitted"))
        assertEquals(listOf("system"), elements("res/xml/network_security_config.xml", "certificates")
            .map { it.getAttribute("src") })
        assertTrue(elements("res/xml/network_security_config.xml", "domain-config").isEmpty())
        assertFalse(application.getAttribute("android:debuggable") == "true")
    }
}
