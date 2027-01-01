package app.hearth.integrations

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * What the app's own configuration promises of a cloud provider's key: that where it is sealed is kept out of every
 * backup and transfer, that it is sealed by the keystore and nowhere else, and that the network rules neither block an
 * address the app's own rule allows nor trust anything but the system's certificates.
 */
class CloudKeyStorageTests {
    private fun document(path: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path)).documentElement

    private fun Element.children(name: String): List<Element> =
        getElementsByTagName(name).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    @Test
    fun `nothing the app keeps is backed up or moved to another device, the sealed keys and the custom address included`() {
        val application = document("src/main/AndroidManifest.xml").children("application").single()
        val rules = document("src/main/res/xml/data_extraction_rules.xml")

        assertEquals("false", application.getAttribute("android:allowBackup"))
        assertEquals("false", application.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
        for (section in listOf("cloud-backup", "device-transfer")) {
            val part = rules.children(section).single()
            val excluded = part.children("exclude").map { it.getAttribute("domain") }.toSet()
            // The keys are sealed in the shared preferences, and the custom provider's address is a file.
            assertTrue(excluded.containsAll(setOf("sharedpref", "file", "root")), section)
            assertTrue(part.children("include").isEmpty(), section)
        }
    }

    @Test
    fun `the network rules trust the system's certificates alone, and name no host of their own`() {
        val manifest = document("src/main/AndroidManifest.xml").children("application").single()
        val config = document("src/main/res/xml/network_security_config.xml")
        val base = config.children("base-config").single()

        assertEquals("@xml/network_security_config", manifest.getAttribute("android:networkSecurityConfig"))
        // Plain HTTP is decided address by address in the app (`CloudAddressPolicy`), which this must not block: a
        // custom provider on the user's own network is reached as their chat server is.
        assertEquals("true", base.getAttribute("cleartextTrafficPermitted"))
        assertEquals(listOf("system"), config.children("certificates").map { it.getAttribute("src") })
        assertTrue(config.children("domain-config").isEmpty())
        assertTrue(config.children("debug-overrides").isEmpty())
    }

    @Test
    fun `a provider's key is sealed by the keystore under a name of its own, and written nowhere else`() {
        val vault = File("src/main/kotlin/app/hearth/integrations/CloudProviderKeyVault.kt").readText()
        val wiring = File("src/main/kotlin/app/hearth/AppDependenciesCloud.kt").readText()

        assertTrue("SealedVault(" in vault)
        assertTrue("keyAlias = \"hearth.cloudProvider.\$provider\"" in vault)
        assertFalse("Log." in vault)
        // The only log beside the providers is the store's, which names a provider and never a key.
        assertTrue("readKey = vault::read, writeKey = vault::write" in wiring)
        assertFalse("getSharedPreferences" in vault + wiring || "writeText" in vault + wiring)
    }

    @Test
    fun `the field a key is typed in is hidden and is never put into saved state`() {
        val page = File("src/main/kotlin/app/hearth/settings/CloudProviderPage.kt").readText()
        val form = File("src/main/kotlin/app/hearth/settings/SettingsPresenterCloudProviders.kt").readText()

        assertTrue("PasswordVisualTransformation()" in page)
        assertFalse("rememberSaveable" in page || "SavedStateHandle" in page + form)
        assertTrue("val keyDraft = MutableStateFlow(\"\")" in form)
    }
}
