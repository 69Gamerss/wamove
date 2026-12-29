package app.wamove.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhatsAppDataTest {
    @get:Rule val temp = TemporaryFolder()

    private val tree by lazy { FileTree(temp.root) }
    private val base = "Android/media/com.whatsapp"

    private fun put(path: String, size: Int = 10, modified: Long = 1_600_000_000_000) =
        File(temp.root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size)); setLastModified(modified) }

    @Test fun `empty folders and markers are not data`() {
        put("$base/WhatsApp/Media/.nomedia", 0)
        File(temp.root, "$base/WhatsApp/Databases").mkdirs()
        assertNull(tree.findWhatsApp(WhatsAppApp.MESSENGER))
    }

    @Test fun `takes the folder with the newest backup and says where it belongs`() {
        put("$base/WhatsApp/Databases/msgstore.db.crypt15", modified = 1_600_000_000_000)
        put("WhatsApp/Databases/msgstore.db.crypt14", modified = 1_700_000_000_000)

        val found = tree.findWhatsApp(WhatsAppApp.MESSENGER)!!

        assertEquals("WhatsApp", found.path)
        assertEquals("$base/WhatsApp", found.target)
        assertEquals(1_700_000_000_000, found.newest!!.modified)
    }

    @Test fun `finds the backup of a second account, and media without any backup`() {
        put("$base/WhatsApp/accounts/1001/Databases/msgstore.db.crypt15")
        assertEquals("msgstore.db.crypt15", tree.findWhatsApp(WhatsAppApp.MESSENGER)!!.newest!!.name)
        put("Android/media/com.whatsapp.w4b/WhatsApp Business/Media/a.jpg")
        assertNull(tree.findWhatsApp(WhatsAppApp.BUSINESS)!!.newest)
    }

    private fun checkSetAside(tree: StorageTree) {
        put("$base/WhatsApp/Databases/msgstore.db.crypt15", 1234, 1_650_000_000_000)
        put("$base/WhatsApp/Media/a.jpg", 77)

        val place = tree.setAside(WhatsAppApp.MESSENGER, "2026-12-30 1005")

        val saved = File(temp.root, "$place/$base/WhatsApp/Databases/msgstore.db.crypt15")
        assertEquals(1234, saved.length())
        assertEquals(1_650_000_000_000, saved.lastModified())
        assertTrue(File(temp.root, "$place/$base/WhatsApp/Media/a.jpg").exists())
        assertNull(tree.findWhatsApp(WhatsAppApp.MESSENGER))
    }

    @Test fun `sets existing data aside by moving it`() = checkSetAside(tree)

    @Test fun `copies, compares and only then removes when moving is refused`() =
        checkSetAside(object : StorageTree by tree { override fun move(from: String, to: String) = false })

    @Test fun `removes nothing when the saved copy is wrong`() {
        val original = put("$base/WhatsApp/Databases/msgstore.db.crypt15", 1000)
        val damaging = object : StorageTree by tree {
            override fun move(from: String, to: String) = false
            override fun createFile(path: String) = tree.createFile(path).also { it.write(1) }
            override fun deleteFile(path: String): Boolean = error("must not delete")
        }
        assertThrows(java.io.IOException::class.java) { damaging.setAside(WhatsAppApp.MESSENGER, "x") }
        assertEquals(1000, original.length())
        assertFalse(original.readBytes().isEmpty())
    }

    @Test fun `a folder that cannot be opened counts as data`() {
        File(temp.root, base).mkdirs()
        val journal = Journal(File(temp.root, "journal"))
        assertFalse(tree.hasOtherWhatsAppData(WhatsAppApp.MESSENGER, journal))
        val closed = object : StorageTree by tree { override fun list(path: String): List<Entry>? = null }
        assertTrue(closed.hasOtherWhatsAppData(WhatsAppApp.MESSENGER, journal))
        journal.close()
    }

    @Test fun `folder sizes leave thumbnails out`() {
        put("DCIM/Camera/a.jpg", 5)
        put("DCIM/.thumbnails/b.jpg", 50)
        assertEquals(FolderSize(1, 5), tree.sizeOf("DCIM"))
    }
}
