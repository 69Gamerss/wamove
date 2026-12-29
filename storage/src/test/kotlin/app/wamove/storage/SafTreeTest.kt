package app.wamove.storage

import android.provider.DocumentsContract
import app.wamove.core.Check
import app.wamove.core.Outcome
import app.wamove.core.ReadProbe
import app.wamove.core.Verdict
import app.wamove.core.WhatsAppApp
import app.wamove.core.WriteProbe
import app.wamove.core.verdict
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SafTreeTest {
    @get:Rule val temp = TemporaryFolder()

    private val media get() = File(temp.root, "Android/media")

    @Before fun storage() {
        media.mkdirs()
        FakeStorageProvider.install(temp.root)
    }

    private fun picked(id: String) = SafTree(
        RuntimeEnvironment.getApplication().contentResolver,
        DocumentsContract.buildTreeDocumentUri(SafTree.STORAGE_AUTHORITY, id),
    )

    private fun backup(): File = File(media, "com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15").apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(5000) { it.toByte() })
    }

    @Test fun `reads a backup through the picked folder`() {
        backup()

        val results = ReadProbe(picked("primary:Android/media")).run(WhatsAppApp.MESSENGER)

        assertEquals(results.toString(), Verdict.WORKS, verdict(results))
    }

    @Test fun `writes, checks and cleans up without touching the backup`() {
        val backup = backup()

        val results = WriteProbe(picked("primary:Android/media"), 2_000_000).run(WhatsAppApp.MESSENGER)

        assertEquals(results.toString(), Verdict.WORKS, verdict(results))
        assertEquals(listOf("WhatsApp"), File(media, "com.whatsapp").list()!!.toList())
        assertTrue(ByteArray(5000) { it.toByte() }.contentEquals(backup.readBytes()))
    }

    @Test fun `works when only WhatsApp's own folder was picked, and skips the other app`() {
        backup()
        val tree = picked("primary:Android/media/com.whatsapp")

        assertEquals(Verdict.WORKS, verdict(WriteProbe(tree, 2_000_000).run(WhatsAppApp.MESSENGER)))
        assertEquals(Outcome.NOTE, WriteProbe(tree).run(WhatsAppApp.BUSINESS).single().outcome)
        assertFalse(File(media, "com.whatsapp.w4b").exists())
    }

    @Test fun `creates a missing package folder and leaves it, because delete would be recursive`() {
        val results = WriteProbe(picked("primary:Android/media"), 2_000_000).run(WhatsAppApp.MESSENGER)

        assertEquals("Left an empty folder: Android/media/com.whatsapp", results.single { it.check == Check.CLEAN_UP }.detail)
        assertEquals(0, File(media, "com.whatsapp").list()!!.size)
    }

    @Test fun `a full folder is not deleted`() {
        backup()

        assertFalse(picked("primary:Android/media").deleteEmptyFolder("Android/media/com.whatsapp"))
        assertTrue(File(media, "com.whatsapp/WhatsApp").exists())
    }

    @Test fun `an existing file is never replaced, and no renamed copy stays behind`() {
        val backup = backup()

        assertThrows(IOException::class.java) {
            picked("primary:Android/media").createFile("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15")
        }
        assertEquals(listOf(backup.name), backup.parentFile!!.list()!!.toList())
    }

    @Test fun `a wrong folder, an SD card and a missing file are recognised`() {
        assertFalse(picked("primary:DCIM").reaches("Android/media/com.whatsapp"))
        assertFalse(picked("1A2B-3C4D:Android/media").reaches("Android/media/com.whatsapp"))
        assertFalse(picked("primary:Android/media/com.whatsapp").reaches("Android/media/com.whatsapp.w4b"))
        assertNull(picked("primary:Android/media").stat("Android/media/com.whatsapp"))
    }
}
