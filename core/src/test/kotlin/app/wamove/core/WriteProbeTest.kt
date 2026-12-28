package app.wamove.core

import java.io.File
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WriteProbeTest {
    @get:Rule val temp = TemporaryFolder()

    private val packageFolder get() = File(temp.root, "Android/media/com.whatsapp")
    private lateinit var real: FileTree

    @Before fun media() {
        File(temp.root, "Android/media").mkdirs()
        real = FileTree(temp.root)
    }

    private fun probe(tree: StorageTree = real) = WriteProbe(tree, testBytes = 3_000_000).run(WhatsAppApp.MESSENGER)

    private fun List<CheckResult>.of(check: Check) = single { it.check == check }

    private fun snapshot() = temp.root.walkTopDown().filter { it.isFile }
        .associate { it.path to Triple(it.length(), it.lastModified(), it.readBytes().contentHashCode()) }

    @Test fun `passes and leaves existing WhatsApp files exactly as they were`() {
        File(packageFolder, "WhatsApp/Databases").mkdirs()
        File(packageFolder, "WhatsApp/Databases/msgstore.db.crypt15").writeBytes(ByteArray(500) { 7 })
        val before = snapshot()

        val results = probe()

        assertEquals(Verdict.WORKS, verdict(results))
        assertTrue(results.all { it.outcome == Outcome.PASS })
        assertEquals("Nothing left behind", results.of(Check.CLEAN_UP).detail)
        assertEquals(before, snapshot())
        assertEquals(listOf("WhatsApp"), packageFolder.list()!!.toList())
    }

    @Test fun `creates a missing package folder and removes it again`() {
        val results = probe()

        assertTrue(results.of(Check.CREATE_FOLDER).detail.endsWith("was missing and could be created"))
        assertTrue(!packageFolder.exists())
        assertTrue(File(temp.root, "Android/media").exists())
    }

    @Test fun `keeps a package folder it made when WhatsApp puts something in it meanwhile`() {
        val tree = object : StorageTree by real {
            override fun setModified(path: String, millis: Long): Boolean {
                File(packageFolder, "WhatsApp").mkdir()
                return real.setModified(path, millis)
            }
        }

        probe(tree)

        assertTrue(File(packageFolder, "WhatsApp").exists())
    }

    @Test fun `with recursive delete, a package folder it made is left alone`() {
        val picker = object : StorageTree by real {
            override val refusesToDeleteFullFolders = false
        }

        val results = probe(picker)

        assertEquals("Left an empty folder: Android/media/com.whatsapp", results.of(Check.CLEAN_UP).detail)
        assertEquals(0, packageFolder.list()!!.size)
    }

    @Test fun `refused folder is a failure and nothing more is tried`() {
        val tree = object : StorageTree by real {
            override fun createFolder(path: String) = false
        }

        val results = probe(tree)

        assertEquals(Verdict.FAILED, verdict(results))
        assertEquals("Could not create Android/media/com.whatsapp", results.last().detail)
    }

    @Test fun `damaged data is noticed and cleaned up`() {
        val tree = object : StorageTree by real {
            override fun openRead(path: String) = real.openRead(path).use { it.readBytes() }.also { it[1_500_000]++ }.inputStream()
        }

        val results = probe(tree)

        assertEquals(Outcome.FAIL, results.of(Check.READ_BACK).outcome)
        assertTrue(!packageFolder.exists())
    }

    @Test fun `a write that breaks halfway is cleaned up`() {
        val tree = object : StorageTree by real {
            override fun createFile(path: String): OutputStream {
                val out = real.createFile(path)
                return object : OutputStream() {
                    override fun write(b: Int) = out.write(b)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        out.write(b, off, len / 2)
                        throw IOException("write failed: ENOSPC (No space left on device)")
                    }
                    override fun close() = out.close()
                }
            }
        }

        val results = probe(tree)

        assertEquals("IOException: ENOSPC (No space left on device)", results.of(Check.WRITE_FILE).detail)
        assertTrue(!packageFolder.exists())
    }

    @Test fun `too little free space stops before anything is created`() {
        val tree = object : StorageTree by real {
            override fun freeBytes() = 1000L
        }

        assertEquals(listOf(Check.FREE_SPACE), probe(tree).map { it.check })
    }

    @Test fun `an access method without dates still counts as working`() {
        val tree = object : StorageTree by real {
            override fun setModified(path: String, millis: Long) = false
        }

        val results = probe(tree)

        assertEquals(Outcome.NOTE, results.of(Check.KEEP_DATE).outcome)
        assertEquals(Verdict.WORKS, verdict(results))
    }
}
