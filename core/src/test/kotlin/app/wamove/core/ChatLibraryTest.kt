package app.wamove.core

import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatLibraryTest {
    @get:Rule val temp = TemporaryFolder()

    private val library by lazy { ChatLibrary(temp.root) }

    private fun add(name: String, text: String) = library.add(name, text.byteInputStream())

    private fun zip(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip -> files.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()) } }
    }.toByteArray().inputStream()

    @Test fun `exports of the same chat become one`() {
        assertEquals("דנה", add("WhatsApp Chat with דנה.txt", "28/12/2026, 10:00 - Dana: a\n28/12/2026, 10:01 - Me: b"))
        assertEquals("דנה", library.add("x.zip", zip("photo.jpg" to "x", "WhatsApp Chat with דנה.txt" to "28.12.26, 10:01 - Me: b\n28.12.26, 10:02 - Dana: c")))
        add("WhatsApp Chat with דנה.txt", "28/12/2026, 10:00 - Dana: a\n28/12/2026, 10:01 - Me: b")

        val chat = library.chats().single()

        assertEquals(listOf("a", "b", "c"), chat.messages.map { it.text })
        assertEquals(2, chat.exports)
    }

    @Test fun `an iPhone export takes its name from the zip file`() {
        assertEquals("Dana", library.add("WhatsApp Chat - Dana.zip", zip("_chat.txt" to "[28/12/2026, 10:00:00] Dana: a")))
    }

    @Test fun `files without a chat are refused and leave nothing behind`() {
        assertNull(add("notes.txt", "milk"))
        assertNull(library.add("x.zip", zip("../../evil.txt" to "milk")))
        assertTrue(library.chats().isEmpty())
        assertEquals(0, temp.root.list()!!.size)
    }

    @Test fun `an endless file is stopped and leaves nothing behind`() {
        val small = ChatLibrary(temp.root, maxBytes = 1000)
        val endless = object : java.io.InputStream() { override fun read() = 'a'.code }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { small.add("x.txt", endless) }
        assertEquals(0, temp.root.list()!!.size)
    }

    @Test fun `the limits count everything already stored, and deleting makes room`() {
        val line = "28/12/2026, 10:00 - Dana: a\n"
        for (small in listOf(ChatLibrary(temp.newFolder(), maxMessages = 5), ChatLibrary(temp.newFolder(), maxBytes = line.length * 5L))) {
            small.add("A.txt", line.repeat(3).byteInputStream())
            org.junit.Assert.assertThrows(ArchiveFullException::class.java) { small.add("B.txt", line.repeat(3).byteInputStream()) }
            assertEquals(listOf("A"), small.chats().map { it.name })
            small.delete("A")
            assertEquals("B", small.add("B.txt", line.repeat(3).byteInputStream()))
        }
    }

    @Test fun `renaming to an existing name combines, deleting removes`() {
        add("WhatsApp Chat with Dana.txt", "28/12/2026, 10:00 - Dana: a")
        add("WhatsApp Chat with Dana Cohen.txt", "28/12/2026, 10:01 - Dana: b")
        library.rename("Dana", "Dana Cohen")
        assertEquals(2, library.chats().single().messages.size)
        library.rename("Dana Cohen", "D")
        assertEquals("D", library.chats().single().name)
        library.delete("D")
        assertTrue(library.chats().isEmpty())
    }

    @Test fun `only nearby addresses, wifi first`() {
        fun ip(text: String) = InetAddress.getByName(text) as Inet4Address
        assertEquals(
            listOf("192.168.1.5", "192.168.49.1"),
            LocalAddresses.pick(listOf("ap0" to ip("192.168.49.1"), "rmnet0" to ip("10.1.1.1"), "tun0" to ip("10.8.0.2"), "wlan0" to ip("192.168.1.5"), "eth0" to ip("8.8.8.8"))),
        )
    }

    @Test fun `the picked folder is used for Android media only`() {
        val main = FileTree(temp.newFolder("main"))
        val other = FileTree(temp.newFolder("picked"))
        other.createFolders("Android/media")
        val tree = RoutedTree(main).apply { picked = other }
        tree.createFolders("Android/media/x")
        tree.createFolders("DCIM")
        assertTrue(other.stat("Android/media/x")!!.isDirectory)
        assertNull(other.stat("DCIM"))
        assertTrue(!tree.move("Android/media/x", "DCIM/x"))
    }
}
