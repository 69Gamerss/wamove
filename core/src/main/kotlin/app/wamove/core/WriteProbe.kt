package app.wamove.core

import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlin.random.Random

/**
 * Finds out whether files can be put into WhatsApp's folder. Works only inside a new folder of its own
 * and removes that again, so files that were already there are never touched.
 */
class WriteProbe(
    private val tree: StorageTree,
    private val testBytes: Long = TEST_BYTES,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    fun run(app: WhatsAppApp): List<CheckResult> {
        val folder = app.folders.first()
        if (!tree.reaches(folder)) {
            return listOf(CheckResult(app, Check.CREATE_FOLDER, Outcome.NOTE, "Outside the folder that was picked"))
        }
        return Run(app, folder).results()
    }

    private inner class Run(private val app: WhatsAppApp, private val folder: String) {
        private val probeFolder = "$folder/wamove-probe-${UUID.randomUUID().toString().take(8)}"
        private val part = "$probeFolder/$FILE_NAME.part"
        private val finished = "$probeFolder/$FILE_NAME"
        private val made = mutableListOf<String>()
        private var expected = ByteArray(0)

        fun results(): List<CheckResult> = buildList {
            try {
                for ((check, step) in steps) {
                    val result = attempt(check, step)
                    add(result)
                    if (result.outcome == Outcome.FAIL) break
                }
            } finally {
                if (made.isNotEmpty()) add(attempt(Check.CLEAN_UP, ::cleanUp))
            }
        }

        private val steps = listOf(
            Check.FREE_SPACE to ::freeSpace,
            Check.CREATE_FOLDER to ::createFolders,
            Check.WRITE_FILE to ::write,
            Check.RENAME to ::rename,
            Check.READ_BACK to ::readBack,
            Check.KEEP_DATE to ::keepDate,
        )

        private fun attempt(check: Check, step: () -> Pair<Outcome, String>): CheckResult {
            val (outcome, detail) = try {
                step()
            } catch (e: Exception) {
                Outcome.FAIL to reason(e)
            }
            return CheckResult(app, check, outcome, detail)
        }

        private fun freeSpace(): Pair<Outcome, String> {
            val free = tree.freeBytes() ?: return Outcome.NOTE to "Unknown"
            return (if (free > testBytes * 2) Outcome.PASS else Outcome.FAIL) to "${formatBytes(free)} free"
        }

        private fun createFolders(): Pair<Outcome, String> {
            val parts = folder.split('/')
            val parents = parts.indices.map { parts.take(it + 1).joinToString("/") }
            for (path in parents + probeFolder) {
                if (tree.stat(path)?.isDirectory == true) continue
                if (!tree.createFolder(path)) {
                    return Outcome.FAIL to "Could not create ${if (path == probeFolder) "a folder inside $folder" else path}"
                }
                made += path
            }
            return Outcome.PASS to if (folder in made) "$folder was missing and could be created" else "$folder was already there"
        }

        private fun write(): Pair<Outcome, String> {
            val digest = MessageDigest.getInstance("SHA-256")
            val block = Random.nextBytes(1 shl 20)
            val start = nanoTime()
            tree.createFile(part).use { out ->
                var left = testBytes
                while (left > 0) {
                    val count = minOf(left, block.size.toLong()).toInt()
                    block[0]++ // no two blocks alike, so a swapped block is noticed
                    out.write(block, 0, count)
                    digest.update(block, 0, count)
                    left -= count
                }
                out.flush()
                (out as? FileOutputStream)?.fd?.sync()
            }
            expected = digest.digest()
            return Outcome.PASS to "${formatBytes(testBytes)} at ${formatSpeed(testBytes, nanoTime() - start)}"
        }

        private fun rename(): Pair<Outcome, String> {
            val renamed = tree.rename(part, FILE_NAME) && tree.stat(finished) != null && tree.stat(part) == null
            return if (renamed) Outcome.PASS to "Name kept exactly" else Outcome.FAIL to "The new name did not appear"
        }

        private fun readBack(): Pair<Outcome, String> {
            val digest = MessageDigest.getInstance("SHA-256")
            tree.openRead(finished).use { input ->
                val buffer = ByteArray(1 shl 20)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return if (digest.digest().contentEquals(expected)) {
                Outcome.PASS to "Identical"
            } else {
                Outcome.FAIL to "The file came back different"
            }
        }

        private fun keepDate(): Pair<Outcome, String> {
            val kept = tree.setModified(finished, OLD_DATE) &&
                tree.stat(finished)?.let { abs(it.modified - OLD_DATE) <= 2_000 } == true
            return if (kept) Outcome.PASS to "An old date was kept" else Outcome.NOTE to "Dates cannot be set this way"
        }

        private fun cleanUp(): Pair<Outcome, String> {
            listOf(part, finished).filter { tree.stat(it) != null }.forEach(tree::deleteFile)
            if (probeFolder in made) tree.deleteEmptyFolder(probeFolder)
            // WhatsApp's own folder goes only if this run made it, and only if Android itself refuses when it is not empty.
            if (tree.refusesToDeleteFullFolders) (made - probeFolder).asReversed().forEach(tree::deleteEmptyFolder)

            if (tree.stat(probeFolder) != null) return Outcome.FAIL to "Left behind: $probeFolder"
            val left = made.filter { tree.stat(it) != null }
            return Outcome.PASS to if (left.isEmpty()) "Nothing left behind" else "Left an empty folder: ${left.last()}"
        }
    }

    companion object {
        const val TEST_BYTES = 32L shl 20
        private const val FILE_NAME = "msgstore-test.db.crypt15"
        private const val OLD_DATE = 1_577_934_245_000L // 2020-01-02
    }
}
