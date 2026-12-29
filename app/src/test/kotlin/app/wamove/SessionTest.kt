package app.wamove

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.wamove.core.Device
import app.wamove.core.FileTree
import app.wamove.core.Kind
import app.wamove.core.PairingCode
import app.wamove.core.RoutedTree
import app.wamove.core.SharedRoot
import app.wamove.core.StorageTree
import app.wamove.core.WhatsAppApp
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.File
import java.io.IOException
import java.net.Socket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The app's own old-phone and new-phone sides, connected to each other on this machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SessionTest {
    @get:Rule val temp = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var old: File
    private lateinit var new: File
    private lateinit var sending: Sending
    private lateinit var receiving: Receiving
    private var installed: Long? = 1_000

    private val folder = "Android/media/com.whatsapp"
    private val backup = "$folder/WhatsApp/Databases/msgstore.db.crypt15"
    private val roots = listOf(SharedRoot(Kind.WHATSAPP, folder, folder), SharedRoot(Kind.FILES, "DCIM", "DCIM"))

    @Before fun phones() {
        old = temp.newFolder("old")
        new = temp.newFolder("new")
        old.put(backup, "old chats")
        old.put("DCIM/a.jpg", "photo")
        sending = Sending(app, FileTree(old), Device("00112233445566778899aabbccddeeff", "Old phone")) { listOf("127.0.0.1") }
        receiving = receiving(FileTree(new))
    }

    @After fun stop() {
        sending.stop()
        receiving.reset()
    }

    private fun receiving(tree: StorageTree) = Receiving(app, tree, patienceMillis = 2_000, newSocket = ::Socket, installedAt = { installed })

    private fun File.put(path: String, text: String) = File(this, path).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(1_600_000_000_000) }

    private fun code() = (sending.state as SendState.Waiting).code!!

    private inline fun <reified T> await(what: () -> Any?): T {
        repeat(1000) {
            shadowOf(Looper.getMainLooper()).idle()
            (what() as? T)?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("Still ${what()}")
    }

    private fun pair(): ReceiveState.Review {
        sending.start(roots)
        receiving.scanned(code())
        return await { receiving.state }
    }

    @Test fun `scan, review, copy, done on both phones`() {
        val offer = pair().offer
        assertEquals("Old phone", offer.device)
        assertEquals(WhatsAppApp.MESSENGER, offer.items[0].app)
        assertEquals(1_600_000_000_000, offer.items[0].backup!!.modified)
        assertTrue(offer.conflicts.isEmpty())
        assertTrue(sending.state is SendState.Connected)

        receiving.start()
        val done = await<ReceiveState.Finished> { receiving.state }

        assertEquals(2, done.summary.copied)
        assertEquals(listOf(WhatsAppApp.MESSENGER), done.apps)
        assertNull(done.saved)
        assertEquals("old chats", File(new, backup).readText())
        await<SendState.Finished> { sending.state }
        assertFalse(File(new, folder).list()!!.any { "probe" in it })
    }

    @Test fun `with chats on the new phone nothing starts before a choice`() {
        new.put(backup, "my own chats")
        val review = pair()
        assertNotNull(review.offer.conflicts.single().here)

        receiving.start()

        assertTrue(receiving.state is ReceiveState.Review)
        assertEquals("my own chats", File(new, backup).readText())
    }

    @Test fun `keeping this phone's chats leaves WhatsApp alone and still brings photos`() {
        new.put(backup, "my own chats")
        pair()
        receiving.choose(WhatsAppApp.MESSENGER, Choice.KEEP)
        receiving.start()
        val done = await<ReceiveState.Finished> { receiving.state }
        assertEquals("my own chats", File(new, backup).readText())
        assertTrue(File(new, "DCIM/a.jpg").exists())
        assertTrue(done.apps.isEmpty())
    }

    @Test fun `using the old phone's chats saves this phone's first`() {
        new.put(backup, "my own chats")
        pair()
        receiving.choose(WhatsAppApp.MESSENGER, Choice.REPLACE)
        receiving.start()

        // Nothing is copied while WhatsApp could still be uninstalled, which would delete the copy.
        val pause = await<ReceiveState.Reinstall> { receiving.state }
        assertEquals("my own chats", File(new, "${pause.saved}/$backup").readText())
        assertFalse(File(new, backup).exists())
        receiving.start()
        assertTrue(receiving.state is ReceiveState.Reinstall)
        installed = null // Uninstalled. Android removes the folder as well.
        File(new, folder).deleteRecursively()
        receiving.refresh()
        assertEquals(listOf(WhatsAppApp.MESSENGER), (receiving.state as ReceiveState.Reinstall).waiting)
        installed = System.currentTimeMillis() + 1
        receiving.refresh()
        assertTrue((receiving.state as ReceiveState.Reinstall).waiting.isEmpty())
        receiving.start()

        val done = await<ReceiveState.Finished> { receiving.state }
        assertEquals("old chats", File(new, backup).readText())
        assertEquals("my own chats", File(new, "${done.saved}/$backup").readText())
    }

    @Test fun `when Android refuses WhatsApp's folder, the picker is asked for before anything moves`() {
        new.put(backup, "my own chats")
        val real = FileTree(new)
        val refusing = object : StorageTree by real {
            override fun createFile(path: String) = if (path.startsWith("Android/")) throw IOException("EACCES") else real.createFile(path)
        }
        val routed = RoutedTree(refusing)
        receiving = receiving(routed)
        pair()
        receiving.choose(WhatsAppApp.MESSENGER, Choice.REPLACE)
        receiving.start()
        await<Any> { (receiving.state as? ReceiveState.Review)?.takeIf { it.needsPicker } }
        assertEquals("my own chats", File(new, backup).readText())

        routed.picked = real
        receiving.picked()
        receiving.start()
        await<ReceiveState.Reinstall> { receiving.state }
        installed = System.currentTimeMillis() + 1
        receiving.refresh()
        receiving.start()
        await<ReceiveState.Finished> { receiving.state }
        assertEquals("old chats", File(new, backup).readText())
    }

    @Test fun `a second phone with the same code is told to scan again`() {
        sending.start(roots)
        val code = code()
        receiving.scanned(code)
        await<ReceiveState.Review> { receiving.state }
        val second = receiving(FileTree(temp.newFolder("second")))
        second.scanned(code)
        assertEquals(R.string.fail_not_paired, await<ReceiveState.Failed> { second.state }.message)
    }

    @Test fun `a lost phone gives a clear answer and Continue goes on`() {
        pair()
        sending.stop()
        receiving.start()
        val failed = await<ReceiveState.Failed> { receiving.state }
        assertEquals(R.string.fail_lost, failed.message)
        receiving.again()
        assertTrue(receiving.state is ReceiveState.Review)
    }

    @Test fun `other codes are explained`() {
        receiving.scanned("https://example.com")
        assertEquals(R.string.scan_wrong_code, (receiving.state as ReceiveState.Scanning).problem)
    }

    @Test fun `without a network there is no code, with one it appears`() {
        var found = emptyList<String>()
        sending = Sending(app, FileTree(old), Device("00112233445566778899aabbccddeeff", "Old")) { found }
        sending.start(roots)
        assertNull((sending.state as SendState.Waiting).code)
        found = listOf("192.168.1.5")
        sending.refresh()
        assertEquals(found, PairingCode.parse(code())!!.addresses)
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `the picture of the code can be read back`() {
        sending.start(roots)
        val picture = qrBitmap(code())
        val pixels = IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(picture.width, picture.height, pixels))))
        assertEquals(code(), read.text)
    }
}
