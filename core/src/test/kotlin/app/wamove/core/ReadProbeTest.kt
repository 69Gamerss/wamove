package app.wamove.core

import java.io.File
import java.io.InputStream
import java.io.IOException
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReadProbeTest {
    @get:Rule val temp = TemporaryFolder()

    private val whatsApp = "Android/media/com.whatsapp/WhatsApp"

    private fun put(path: String, bytes: Int, modified: Long = 1_700_000_000_000): File =
        File(temp.root, path).apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(bytes) { it.toByte() })
            setLastModified(modified)
        }

    private fun probe(tree: StorageTree = FileTree(temp.root), nanoTime: () -> Long = System::nanoTime) =
        ReadProbe(tree, ZoneOffset.UTC, nanoTime).run(WhatsAppApp.MESSENGER)

    private fun List<CheckResult>.detail(check: Check) = single { it.check == check }.detail

    @Test fun `no folder means nothing to test, not a failure`() {
        assertEquals(Verdict.NOTHING_THERE, verdict(probe()))
    }

    @Test fun `counts each part and reads the backup and a media file`() {
        put("$whatsApp/Databases/msgstore.db.crypt15", 3000)
        put("$whatsApp/Backups/wa.db.crypt15", 10)
        put("$whatsApp/Media/WhatsApp Images/IMG-1.jpg", 2048)
        put("$whatsApp/Media/WhatsApp Images/Sent/IMG-2.jpg", 2048)
        put("$whatsApp/.trash/x", 5)

        val results = probe()

        assertEquals(Verdict.WORKS, verdict(results))
        assertEquals(
            "Backups 1 files 10 bytes, Databases 1 files 2.9 KB, Media 2 files 4.0 KB, Other 1 files 5 bytes",
            results.detail(Check.LISTING),
        )
        assertTrue(results.detail(Check.BACKUP_READ).startsWith("Read 2.9 KB of 2.9 KB"))
    }

    @Test fun `newest backup is chosen by date, not by name`() {
        put("$whatsApp/Databases/msgstore-2026-12-01.1.db.crypt15", 100, modified = 1_766_000_000_000)
        put("$whatsApp/Databases/msgstore.db.crypt15", 200, modified = 1_765_000_000_000)

        val found = probe().detail(Check.BACKUP_FOUND)

        assertTrue(found, found.startsWith("2 files, newest first: msgstore-2026-12-01.1.db.crypt15 100 bytes 2025-12-17"))
    }

    @Test fun `finds the backup of a second account and of an old style folder`() {
        put("$whatsApp/accounts/1001/Databases/msgstore.db.crypt15", 100)
        put("WhatsApp/Databases/msgstore.db.crypt14", 100)

        val results = probe()

        assertEquals(2, results.count { it.check == Check.BACKUP_READ && it.outcome == Outcome.PASS })
    }

    @Test fun `a folder that cannot be opened is a failure`() {
        put("$whatsApp/Databases/msgstore.db.crypt15", 100)
        val tree = object : StorageTree by FileTree(temp.root) {
            override fun list(path: String) = if (path.endsWith("Databases")) null else FileTree(temp.root).list(path)
        }

        val results = probe(tree)

        assertEquals(Verdict.FAILED, verdict(results))
        assertTrue(results.detail(Check.LISTING).contains("1 folders could not be opened"))
    }

    @Test fun `a backup that lists but does not open is a failure without its path`() {
        put("$whatsApp/Databases/msgstore.db.crypt15", 100)
        val tree = object : StorageTree by FileTree(temp.root) {
            override fun openRead(path: String): InputStream =
                throw IOException("/storage/emulated/0/$path: open failed: EACCES (Permission denied)")
        }

        assertEquals("IOException: EACCES (Permission denied)", probe(tree).detail(Check.BACKUP_READ))
    }

    @Test fun `a backup cut short is a failure`() {
        put("$whatsApp/Databases/msgstore.db.crypt15", 100)
        val tree = object : StorageTree by FileTree(temp.root) {
            override fun openRead(path: String) = ByteArray(40).inputStream()
        }

        assertEquals("Stopped after 40 bytes of 100 bytes", probe(tree).detail(Check.BACKUP_READ))
    }

    @Test fun `names of media files never reach the report`() {
        put("$whatsApp/Media/WhatsApp Documents/Divorce papers Dana.pdf", 100)
        val broken = object : StorageTree by FileTree(temp.root) {
            override fun openRead(path: String): InputStream = throw IOException(path)
        }

        for (results in listOf(probe(), probe(broken))) {
            assertFalse(results.any { "Dana" in it.detail || "Documents" in it.detail })
        }
    }

    @Test fun `never writes, renames or deletes`() {
        put("$whatsApp/Databases/msgstore.db.crypt15", 100)
        put("$whatsApp/Media/a.jpg", 100)
        val real = FileTree(temp.root)
        val readOnly = object : StorageTree by real {
            override fun createFolder(path: String) = error("write")
            override fun createFile(path: String) = error("write")
            override fun rename(path: String, newName: String) = error("write")
            override fun setModified(path: String, millis: Long) = error("write")
            override fun deleteFile(path: String) = error("write")
            override fun deleteEmptyFolder(path: String) = error("write")
        }

        assertEquals(Verdict.WORKS, verdict(probe(readOnly)))
    }

    @Test fun `a very large folder stops at the time limit and says so`() {
        put("$whatsApp/Media/a.jpg", 100)
        var now = 0L
        val results = probe(nanoTime = { now.also { now += 40_000_000_000 } })

        assertTrue(results.detail(Check.LISTING).contains("stopped after 60s"))
    }
}
