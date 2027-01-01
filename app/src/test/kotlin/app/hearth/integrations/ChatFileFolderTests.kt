package app.hearth.integrations

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Test

/** The folder a chat's file waits in to be shared. */
class ChatFileFolderTests {
    private val root = Files.createTempDirectory("chat-files").toFile()
    private val folder = File(root, "chats")
    private val subject = ChatFileFolder(folder)

    @After
    fun tidy() {
        root.deleteRecursively()
    }

    private fun address(file: File) = "content://app.hearth.android.files/exports/chats/${file.parentFile?.name}/${file.name.replace(" ", "%20")}"

    @Test
    fun `a file is alone in a folder with a made-up name, and making room for the next removes it`() {
        val first = subject.newFile("Tea time.pdf").apply { writeText("one") }

        val second = subject.newFile("Tea time.pdf").apply { writeText("two") }

        assertFalse(first.exists())
        assertEquals(listOf(second.parentFile), folder.listFiles()?.toList())
        assertEquals(folder, second.parentFile?.parentFile)
        assertEquals(second.parentFile?.name, ChatFileFolder.ownFolder(address(second)))
    }

    @Test
    fun `a name that leads out of its folder is refused, and nothing is left of it`() {
        File(root, "kept.txt").writeText("kept")

        listOf("../kept.txt", "../../kept.txt", "a/../../b.html", "..").forEach { name ->
            assertFailsWith<IOException>(name) { subject.newFile(name) }
        }

        assertEquals("kept", File(root, "kept.txt").readText())
        assertTrue(folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun `a file is removed by its address or as itself, with its folder`() {
        val first = subject.newFile("Tea.html").apply { writeText("one") }
        subject.remove(address(first))
        assertTrue(folder.listFiles().isNullOrEmpty())

        val second = subject.newFile("Tea.html").apply { writeText("two") }
        subject.remove(second)
        assertTrue(folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun `an address that is none of this folder's removes nothing`() {
        val file = subject.newFile("Tea.html").apply { writeText("one") }
        File(root, "kept.txt").writeText("kept")
        val addresses = listOf(
            "content://app.hearth.android.files/exports/chats/../Tea.html",
            "content://app.hearth.android.files/exports/chats/%2E%2E/Tea.html",
            "content://app.hearth.android.files/exports/chats/Tea.html",
            "content://app.hearth.android.files/exports/chats/${file.parentFile?.name}",
            "Tea.html",
            "",
        )

        addresses.forEach {
            assertNull(ChatFileFolder.ownFolder(it), it)
            subject.remove(it)
        }
        subject.remove(File(root, "kept.txt"))

        assertTrue(file.exists())
        assertTrue(File(root, "kept.txt").exists())
    }

    @Test
    fun `a page to print holds as many pictures as a sixteenth of the app's memory, and never more than a page may`() {
        val megabyte = 1024L * 1024

        assertEquals(15 * megabyte, pdfPictureBudget(512 * megabyte))
        assertEquals(15 * megabyte, pdfPictureBudget(256 * megabyte))
        assertEquals(12 * megabyte, pdfPictureBudget(192 * megabyte))
        assertEquals(6 * megabyte, pdfPictureBudget(96 * megabyte))
    }
}
