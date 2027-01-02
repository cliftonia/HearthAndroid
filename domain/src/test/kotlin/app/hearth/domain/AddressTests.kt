package app.hearth.domain

import app.hearth.data.hearthJson
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Addresses as the user types them, the sync switch that needs one, and settings saved by an older app. */
class AddressTests {
    @Test
    fun `an address is trimmed, a bare host is HTTPS unless it is on the user's own network, and a typed scheme is kept`() {
        assertEquals("https://chat.example", ServerSettings.normalised("chat.example", isPlainAtHome = true))
        assertEquals("https://chat.example:11434", ServerSettings.normalised("  chat.example:11434 \n", isPlainAtHome = true))
        assertEquals("http://chat.example:11434", ServerSettings.normalised("http://chat.example:11434", isPlainAtHome = true))
        assertEquals("http://10.0.0.2", ServerSettings.normalised("10.0.0.2", isPlainAtHome = true))
        assertEquals("http://192.168.1.20:11434", ServerSettings.normalised("192.168.1.20:11434", isPlainAtHome = true))
        assertEquals("http://localhost:11434", ServerSettings.normalised("localhost:11434", isPlainAtHome = true))
        assertEquals("http://my-mac.local:11434", ServerSettings.normalised("my-mac.local:11434", isPlainAtHome = true))
        assertEquals("https://192.168.1.20", ServerSettings.normalised("https://192.168.1.20", isPlainAtHome = true))
        assertEquals("https://server.example.ts.net", ServerSettings.normalised("server.example.ts.net", isPlainAtHome = true))
        assertEquals("https://8.8.8.8:11434", ServerSettings.normalised("8.8.8.8:11434", isPlainAtHome = true))
    }

    @Test
    fun `nothing usable is no address at all`() {
        assertNull(ServerSettings.normalised("", isPlainAtHome = true))
        assertNull(ServerSettings.normalised("   ", isPlainAtHome = true))
        assertNull(ServerSettings.normalised("not an address", isPlainAtHome = true))
        assertNull(ServerSettings.normalised("://", isPlainAtHome = true))
        assertNull(ServerSettings.normalised("http://", isPlainAtHome = true))
    }

    @Test
    fun `an address a key or token goes to is HTTPS unless plain HTTP is typed`() {
        assertEquals("https://hub.example:8765", SyncSettings(hubAddress = " hub.example:8765 ").hubUrl)
        assertEquals("http://hub.example", SyncSettings(hubAddress = "http://hub.example").hubUrl)
        assertEquals("https://192.168.1.20:8765", SyncSettings(hubAddress = "192.168.1.20:8765").hubUrl)
        assertEquals("https://192.168.1.20:1234", CustomProvider("Mine", "192.168.1.20:1234").url)
        assertNull(SyncSettings(hubAddress = "  ").hubUrl)
        assertNull(SyncSettings(hubAddress = "no hub here").hubUrl)
    }

    @Test
    fun `sync runs only when it is switched on and has a hub`() {
        assertTrue(SyncSettings(hubAddress = "hub.example", isEnabled = true).canSync)
        assertFalse(SyncSettings(hubAddress = "hub.example", isEnabled = false).canSync)
        assertFalse(SyncSettings(hubAddress = "", isEnabled = true).canSync)
        assertTrue(SyncSettings(hubAddress = "hub.example").hasHub)
        assertFalse(SyncSettings(hubAddress = "no hub here").hasHub)
    }

    @Test
    fun `only the chats among changed keys are named to the open chat`() {
        val chat = ConversationId("6f1d1a52-0d0b-4a8e-9a49-6a4d3f3a9c11")
        val keys = setOf(SyncItemKey.conversation(chat), SyncItemKey.project(ProjectId("p")), SyncItemKey.memory("m"))
        assertEquals(setOf(chat), keys.conversationIds)
        assertTrue(emptySet<SyncItemKey>().conversationIds.isEmpty())
    }

    @Test
    fun `a picture model the app no longer knows is read as no choice, and the rest of the settings are kept`() {
        val text = """{"ollamaAddress":"chat.example","imageModel":"RETIRED_MODEL"}"""
        val settings = hearthJson.decodeFromString(ServerSettings.serializer(), text)
        assertNull(settings.imageModel)
        assertEquals("chat.example", settings.ollamaAddress)
    }
}
