package app.wamove.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Two instances on this machine: an "old phone" folder and a "new phone" folder, with a real encrypted connection. */
class TransferTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var old: File
    private lateinit var new: File
    private lateinit var journalFile: File
    private val closing = mutableListOf<AutoCloseable>()

    private val whatsApp = SharedRoot(Kind.WHATSAPP, "Android/media/com.whatsapp", "Android/media/com.whatsapp")
    private val photos = SharedRoot(Kind.FILES, "DCIM", "DCIM")

    @Before fun folders() {
        old = temp.newFolder("old")
        new = temp.newFolder("new")
        journalFile = File(temp.root, "journal")
    }

    @After fun close() = closing.asReversed().forEach { it.close() }

    private fun File.put(path: String, bytes: ByteArray, modified: Long = 1_600_000_000_000): File =
        File(this, path).apply { parentFile!!.mkdirs(); writeBytes(bytes); setLastModified(modified) }

    private fun File.content() = walkTopDown().filter { it.isFile }.associate { it.relativeTo(this).invariantSeparatorsPath to sha256(it.readBytes()).toList() }

    private fun server(vararg roots: SharedRoot, tree: StorageTree = FileTree(old)) =
        SendServer(tree, roots.toList(), DEVICE).also { it.start(); closing += it }

    private class Phone(val pairing: Pairing, val manifest: Manifest)

    private fun phone(server: SendServer, port: Int = server.port): Phone {
        val code = server.pairingCode(listOf("127.0.0.1"))
        val pairing = Pairing(PairingCode(code.addresses, port, code.token, code.fingerprint), "New phone")
        return Phone(pairing, pairing.connect().use { it.manifest() })
    }

    private fun Phone.receive(tree: StorageTree = FileTree(new), patience: Long = 20_000, onProgress: (Progress) -> Unit = {}): Summary =
        Journal(journalFile).use { Receiver(tree, pairing, manifest, it, patience, 10, onProgress).run() }

    /** Passes bytes on, and cuts the line whenever the next limit is reached. */
    private inner class Cable(private val target: Int, limits: List<Long>) : AutoCloseable {
        private val limits = CopyOnWriteArrayList(limits)
        private val server = ServerSocket(0)
        val cuts = AtomicInteger()
        val port get() = server.localPort

        init {
            closing += this
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val near = try { server.accept() } catch (_: IOException) { return@thread }
                    val far = Socket("127.0.0.1", target)
                    thread(isDaemon = true) { copy(near, far, null) }
                    thread(isDaemon = true) { copy(far, near, AtomicLong()) }
                }
            }
        }

        private fun copy(from: Socket, to: Socket, passed: AtomicLong?) = try {
            val buffer = ByteArray(8192)
            while (true) {
                val count = from.getInputStream().read(buffer)
                if (count < 0) break
                if (passed != null && limits.isNotEmpty() && passed.addAndGet(count.toLong()) > limits.first()) {
                    limits.removeAt(0)
                    cuts.incrementAndGet()
                    break
                }
                to.getOutputStream().write(buffer, 0, count)
            }
        } catch (_: IOException) {
        } finally {
            from.close()
            to.close()
        }

        override fun close() = server.close()
    }

    @Test fun `copies everything with content, dates and folders, and leaves the old phone as it was`() {
        old.put("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15", Random(1).nextBytes(3_000_000), 1_650_000_000_000)
        old.put("Android/media/com.whatsapp/WhatsApp/Media/.nomedia", ByteArray(0))
        old.put("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/תמונה 1.jpg", Random(2).nextBytes(5000))
        repeat(200) { old.put("DCIM/Camera/$it.jpg", Random(it).nextBytes(it * 10)) }
        val before = old.content()
        val finished = AtomicInteger()
        val server = SendServer(FileTree(old), listOf(whatsApp, photos), DEVICE, listener = object : SendServer.Listener {
            override fun onFinished() { finished.incrementAndGet() }
        }).also { it.start(); closing += it }

        var last = Progress()
        val summary = phone(server).receive { last = it }

        assertEquals(before, new.content())
        assertEquals(before, old.content())
        assertEquals(203, summary.copied)
        assertTrue(summary.failures.isEmpty())
        assertEquals(1_650_000_000_000, File(new, "Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15").lastModified())
        assertEquals(last.bytesTotal, last.bytesDone)
        assertEquals(203, last.filesDone)
        repeat(100) { if (finished.get() == 0) Thread.sleep(10) }
        assertEquals(1, finished.get())
    }

    @Test fun `goes on after several dropped connections without starting big files again`() {
        old.put("DCIM/big.mp4", Random(1).nextBytes(12_000_000))
        old.put("DCIM/small.jpg", Random(2).nextBytes(1000))
        val sent = AtomicLong()
        val server = SendServer(FileTree(old), listOf(photos), DEVICE, listener = object : SendServer.Listener {
            override fun onSent(bytes: Int) { sent.addAndGet(bytes.toLong()) }
        }).also { it.start(); closing += it }
        val first = phone(server)
        val cable = Cable(server.port, listOf(4_000_000L, 3_000_000L, 100L))
        // Same pairing, but through the cable from here on.
        val rerouted = Phone(first.pairing.through(cable.port), first.manifest)

        var lost = 0
        var last = Progress()
        val summary = rerouted.receive {
            if (it.reconnecting) lost++
            last = it
            assertTrue("$it", it.bytesDone <= it.bytesTotal)
        }

        assertEquals(last.bytesTotal, last.bytesDone)

        assertEquals(old.content(), new.content())
        assertEquals(2, summary.copied)
        assertEquals(3, cable.cuts.get())
        assertTrue(lost >= 3)
        assertTrue("sent ${sent.get()}", sent.get() < 12_001_000 + 9_000_000)
        assertFalse(File(new, "DCIM/big.mp4$PART_SUFFIX").exists())
    }

    private fun Pairing.through(port: Int): Pairing {
        val code = Pairing::class.java.getDeclaredField("code").apply { isAccessible = true }.get(this) as PairingCode
        val secret = Pairing::class.java.getDeclaredField("secret").apply { isAccessible = true }.get(this) as ByteArray
        return Pairing(PairingCode(code.addresses, port, secret, code.fingerprint), "New phone")
    }

    @Test fun `resumes from the byte where an earlier run was stopped`() {
        old.put("DCIM/big.mp4", Random(1).nextBytes(8_000_000))
        val sent = AtomicLong()
        val server = SendServer(FileTree(old), listOf(photos), DEVICE, listener = object : SendServer.Listener {
            override fun onSent(bytes: Int) { sent.addAndGet(bytes.toLong()) }
        }).also { it.start(); closing += it }
        val phone = phone(server)
        lateinit var receiver: Receiver
        Journal(journalFile).use { journal ->
            val real = FileTree(new)
            val stopping = object : StorageTree by real {
                override fun createFile(path: String): OutputStream {
                    val out = real.createFile(path)
                    var left = 2_000_000
                    return object : OutputStream() {
                        override fun write(b: Int) = out.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            out.write(b, off, len)
                            left -= len
                            if (left < 0) receiver.cancel()
                        }
                        override fun close() = out.close()
                    }
                }
            }
            receiver = Receiver(stopping, phone.pairing, phone.manifest, journal, 20_000, 10)
            assertThrows(CancelledException::class.java) { receiver.run() }
        }
        val kept = File(new, "DCIM/big.mp4$PART_SUFFIX").length()
        assertTrue("kept $kept", kept in 1 until 8_000_000)
        Thread.sleep(200)
        sent.set(0)

        phone.receive()

        assertEquals(8_000_000 - kept, sent.get())
        assertEquals(old.content(), new.content())
    }

    @Test fun `a file that changed since it was half copied is copied fresh`() {
        old.put("DCIM/a.bin", Random(1).nextBytes(500_000))
        val server = server(photos)
        val file = RemoteFile(0, "a.bin", 500_000, 1_600_000_000_000)
        Journal(journalFile).use { it.start("DCIM/a.bin", file) }
        new.put("DCIM/a.bin$PART_SUFFIX", ByteArray(100_000))
        val phone = phone(server)
        old.put("DCIM/a.bin", Random(9).nextBytes(400_000), 1_700_000_000_000)

        phone.receive()

        assertEquals(old.content(), new.content())
    }

    @Test fun `a damaged half copy is noticed and copied again`() {
        old.put("DCIM/a.bin", Random(1).nextBytes(500_000))
        val phone = phone(server(photos))
        Journal(journalFile).use { it.start("DCIM/a.bin", phone.manifest.files.single()) }
        new.put("DCIM/a.bin$PART_SUFFIX", ByteArray(100_000) { 7 })

        val summary = phone.receive()

        assertEquals(1, summary.copied)
        assertEquals(old.content(), new.content())
    }

    @Test fun `identical photos are skipped, clashes get a new name, a second run adds nothing`() {
        old.put("DCIM/same.jpg", ByteArray(500) { 1 })
        old.put("DCIM/clash.jpg", ByteArray(500) { 2 })
        old.put("DCIM/clash2.jpg", ByteArray(700) { 3 })
        new.put("DCIM/same.jpg", ByteArray(500) { 1 })
        new.put("DCIM/clash.jpg", ByteArray(500) { 9 })
        new.put("DCIM/clash2.jpg", ByteArray(10) { 9 })
        val phone = phone(server(photos))

        val first = phone.receive()

        assertEquals(1, first.alreadyThere)
        assertEquals(2, first.renamed)
        assertArrayEquals(ByteArray(500) { 9 }, File(new, "DCIM/clash.jpg").readBytes())
        assertArrayEquals(ByteArray(500) { 2 }, File(new, "DCIM/clash (1).jpg").readBytes())
        val after = new.content()

        assertEquals(3, phone.receive().alreadyThere)
        journalFile.delete() // Also without its memory, for example after a new install.
        assertEquals(3, phone.receive().alreadyThere)
        assertEquals(after, new.content())
    }

    @Test fun `WhatsApp files that are already there are never replaced`() {
        old.put("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15", ByteArray(100) { 1 })
        new.put("Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15", ByteArray(100) { 2 })

        val summary = phone(server(whatsApp)).receive()

        assertEquals(Problem.ALREADY_THERE, summary.failures.single().problem)
        assertArrayEquals(ByteArray(100) { 2 }, File(new, "Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15").readBytes())
    }

    @Test fun `a newer backup replaces the one from the round before`() {
        val path = "Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15"
        old.put(path, ByteArray(100) { 1 })
        val server = server(whatsApp)
        val phone = phone(server)
        phone.receive()
        old.put(path, ByteArray(120) { 2 }, 1_700_000_000_000)

        val again = Phone(phone.pairing, phone.pairing.connect().use { it.manifest() })

        assertEquals(1, again.receive().copied)
        assertEquals(old.content(), new.content())
    }

    @Test fun `a newer backup does not replace a file that was here before or was changed since`() {
        val path = "Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15"
        val second = "Android/media/com.whatsapp/WhatsApp/Databases/wa.db.crypt15"
        old.put(path, ByteArray(100) { 1 })
        old.put(second, ByteArray(100) { 1 })
        new.put(path, ByteArray(100) { 1 }) // identical, but not ours
        val phone = phone(server(whatsApp))
        phone.receive()
        new.put(second, ByteArray(90) { 5 }) // ours, then changed
        old.put(path, ByteArray(120) { 2 }, 1_700_000_000_000)
        old.put(second, ByteArray(120) { 2 }, 1_700_000_000_000)

        val summary = Phone(phone.pairing, phone.pairing.connect().use { it.manifest() }).receive()

        assertEquals(2, summary.failures.count { it.problem == Problem.ALREADY_THERE })
        assertArrayEquals(ByteArray(100) { 1 }, File(new, path).readBytes())
        assertArrayEquals(ByteArray(90) { 5 }, File(new, second).readBytes())
    }

    @Test fun `folders that aim at the wrong place are refused`() {
        for (bad in listOf(
            SharedRoot(Kind.FILES, "DCIM", "Android/media/com.whatsapp"), SharedRoot(Kind.FILES, "DCIM", "android/data"),
            SharedRoot(Kind.FILES, "DCIM", "../x"), SharedRoot(Kind.WHATSAPP, "DCIM", "DCIM"), SharedRoot(Kind.FILES, "DCIM", "WaMove/x"),
        )) assertThrows(bad.toString(), IOException::class.java) { phone(server(bad)) }
        old.put("DCIM/a.jpg", ByteArray(1))
        assertThrows(IOException::class.java) { phone(server(photos, photos)) }
    }

    @Test fun `an old style folder lands where new WhatsApp versions look`() {
        old.put("WhatsApp/Databases/msgstore.db.crypt14", ByteArray(10))
        phone(server(SharedRoot(Kind.WHATSAPP, "WhatsApp", "Android/media/com.whatsapp/WhatsApp"))).receive()
        assertTrue(File(new, "Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt14").exists())
    }

    @Test fun `one unreadable or missing file does not stop the rest`() {
        old.put("DCIM/a.jpg", ByteArray(10))
        old.put("DCIM/bad.jpg", ByteArray(10))
        old.put("DCIM/gone.jpg", ByteArray(10))
        val real = FileTree(old)
        val phone = phone(server(photos, tree = object : StorageTree by real {
            override fun openRead(path: String): InputStream {
                if ("bad" !in path) return real.openRead(path)
                return object : InputStream() {
                    override fun read() = throw IOException("I/O error")
                    override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("I/O error")
                }
            }
        }))
        File(old, "DCIM/gone.jpg").delete()

        val summary = phone.receive()

        assertEquals(1, summary.copied)
        assertEquals(setOf("DCIM/bad.jpg", "DCIM/gone.jpg"), summary.failures.map { it.target }.toSet())
        assertEquals(setOf("a.jpg"), File(new, "DCIM").list()!!.toSet())
    }

    @Test fun `only offered folders can be read`() {
        old.put("DCIM/a.jpg", ByteArray(10))
        old.put("Secret/b.txt", ByteArray(10))
        phone(server(photos)).pairing.connect().use { link ->
            assertNull(link.hash(RemoteFile(0, "../Secret/b.txt", 10, 0)))
            assertNull(link.hash(RemoteFile(5, "b.txt", 10, 0)))
            link.fetch(listOf(SenderLink.Request(RemoteFile(0, "../Secret/b.txt", 10, 0), 0))) { _, incoming -> assertNull(incoming) }
        }
    }

    @Test fun `too little space stops before the first byte`() {
        old.put("DCIM/a.jpg", ByteArray(10))
        val real = FileTree(new)
        val full = object : StorageTree by real { override fun freeBytes() = 1000L }
        val phone = phone(server(photos))
        assertThrows(NotEnoughSpaceException::class.java) { phone.receive(full) }
        assertEquals(0, new.list()!!.size)
    }

    @Test fun `a full or refusing storage is reported at once, not retried as a lost connection`() {
        old.put("DCIM/a.jpg", ByteArray(10))
        val real = FileTree(new)
        val broken = object : StorageTree by real { override fun createFile(path: String) = throw IOException("ENOSPC") }
        val phone = phone(server(photos))
        assertEquals("ENOSPC", assertThrows(IOException::class.java) { phone.receive(broken) }.message)
    }

    @Test fun `gives up with a clear error when the old phone stays away`() {
        old.put("DCIM/a.jpg", ByteArray(10))
        val server = server(photos)
        val phone = phone(server)
        server.close()
        assertThrows(ConnectionLostException::class.java) { phone.receive(patience = 200) }
    }

    @Test fun `a phone that connects while the old phone stops is not served`() {
        old.put("DCIM/a.jpg", ByteArray(10))
        val arrived = CountDownLatch(1)
        // Hands over the connection only after the stop, as Linux and Android sometimes do.
        val late = object : ServerSocket() {
            override fun accept(): Socket = super.accept().also {
                arrived.countDown()
                while (!isClosed) Thread.sleep(1)
            }
        }
        val server = SendServer(FileTree(old), listOf(photos), DEVICE, server = late).also { it.start(); closing += it }
        thread { arrived.await(); server.close() }
        assertThrows(IOException::class.java) { Pairing(server.pairingCode(listOf("127.0.0.1")), "New phone").connect().use { it.manifest() } }
    }

    @Test fun `journal survives a cut off last line and odd names`() {
        val file = RemoteFile(0, "x", 5, 6)
        Journal(journalFile).use { it.finish("a\tb%09\n.jpg", file, "c%\n", ByteArray(32)) }
        journalFile.appendText("done\t5\t6\thalf")
        Journal(journalFile).use {
            assertEquals("c%\n", it.copiedAs("a\tb%09\n.jpg", file))
            assertNull(it.copiedAs("half", file))
            it.finish("next", file, "next", ByteArray(32))
        }
        Journal(journalFile).use { assertEquals("next", it.copiedAs("next", file)) }
    }

    @Test fun `new names keep the ending`() {
        assertEquals(listOf("a/b.tar (1).gz", "a/b.tar (2).gz"), Receiver.numberedNames("a/b.tar.gz").take(2).toList())
        assertEquals("a/.nomedia (1)", Receiver.numberedNames("a/.nomedia").first())
        assertEquals("x (1)", Receiver.numberedNames("x").first())
    }

    @Test fun `speed and time left`() {
        var now = 0L
        val meter = SpeedMeter { now }
        assertEquals(0, meter.bytesPerSecond(0))
        now = 2_000_000_000
        assertEquals(500, meter.bytesPerSecond(1000))
        now = 60_000_000_000
        meter.bytesPerSecond(1000)
        now = 75_000_000_000
        assertEquals(0, meter.bytesPerSecond(1000))
        assertNull(SpeedMeter.secondsLeft(10, 0))
        assertEquals(4L, SpeedMeter.secondsLeft(2000, 500))
    }

    @Test fun `continuing is told apart from WhatsApp data of someone else`() {
        val path = "Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15"
        old.put(path, ByteArray(100) { 1 })
        val phone = phone(server(whatsApp))
        phone.receive()
        val tree = FileTree(new)
        fun other(journal: File) = Journal(journal).use { tree.hasOtherWhatsAppData(WhatsAppApp.MESSENGER, it) }

        assertFalse(other(journalFile))
        assertTrue("another old phone", other(File(temp.root, "journal of another phone")))
        new.put(path, ByteArray(100) { 1 }, 1_700_000_000_000)
        assertTrue("WhatsApp made a new backup", other(journalFile))
    }

    @Test fun `impossible sizes are refused`() {
        old.put("DCIM/a.jpg", ByteArray(1))
        old.put("DCIM/b.jpg", ByteArray(1))
        val real = FileTree(old)
        for (size in listOf(Long.MAX_VALUE - 1000, Long.MAX_VALUE / 2, -1)) {
            val lying = object : StorageTree by real {
                override fun list(path: String) = real.list(path)?.map { if (it.isDirectory) it else it.copy(size = size) }
            }
            assertThrows(IOException::class.java) { phone(server(photos, tree = lying)) }
        }
    }

    @Test fun `trash and thumbnails stay behind`() {
        for (name in listOf("a.jpg", ".trashed-1-b.jpg", ".pending-1-c.jpg", ".thumbnails/d.jpg")) old.put("DCIM/$name", ByteArray(1))
        assertEquals(listOf("a.jpg"), phone(server(photos)).manifest.files.map { it.path })
    }

    @Test fun `folders inside chosen folders are not sent twice`() {
        assertEquals(listOf("DCIM", "DCIMx", "Music/a"), withoutNested(listOf("DCIM/Camera", "DCIM", "dcim", "DCIMx", "Music/a")))
        assertTrue(canShare("Music/a"))
        for (bad in listOf("", "Android", "Andr\u200Boid/media", "\uFF21ndroid", "And\u3164roid", "a\uFE0Fndroid", "Android/media/com.whatsapp", "WaMove")) assertFalse(bad, canShare(bad))
    }

    private companion object {
        val DEVICE = Device("0123456789abcdef", "Old phone")
    }
}
