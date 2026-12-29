package app.wamove.core

import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

data class Progress(
    val filesDone: Int = 0,
    val filesTotal: Int = 0,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val bytesPerSecond: Long = 0,
    val reconnecting: Boolean = false,
) {
    val secondsLeft get() = SpeedMeter.secondsLeft(bytesTotal - bytesDone, bytesPerSecond)
}

enum class Problem { GONE, UNREADABLE, DAMAGED, ALREADY_THERE, NOT_WRITTEN }

data class Failure(val target: String, val problem: Problem)

data class Summary(val copied: Int, val alreadyThere: Int, val renamed: Int, val failures: List<Failure>, val written: List<String>)

class NotEnoughSpaceException(val needed: Long, val free: Long) : IOException("Not enough space")

class CancelledException : IOException("Cancelled")

/** The old phone could not be reached for a long time. Starting again goes on where it stopped. */
class ConnectionLostException(cause: IOException) : IOException("Connection lost", cause)

/**
 * Runs on the new phone. Copies what [manifest] lists into [tree]. Every file goes to a temporary file first,
 * is checked, and only then gets its real name. A file this app did not write is never replaced.
 */
class Receiver(
    private val tree: StorageTree,
    private val pairing: Pairing,
    private val manifest: Manifest,
    private val journal: Journal,
    private val patienceMillis: Long = 5 * 60_000,
    private val firstPauseMillis: Long = 1_000,
    private val onProgress: (Progress) -> Unit = {},
) {
    private val cancelled = AtomicBoolean()

    @Volatile
    private var link: SenderLink? = null

    private val meter = SpeedMeter()
    private var progress = Progress(filesTotal = manifest.files.size, bytesTotal = manifest.files.sumOf { it.size })
    private var lastShown = 0L

    /** Only ever grows, also when a half file has to be asked for again. */
    private var received = 0L

    private val folders = HashSet<String>()
    private val failures = mutableListOf<Failure>()
    private val written = mutableListOf<String>()
    private var copied = 0
    private var alreadyThere = 0
    private var renamed = 0

    fun cancel() {
        cancelled.set(true)
        link?.close()
    }

    /** Throws [NotEnoughSpaceException]. Meant for before anything on this phone is moved out of the way. */
    fun checkSpace() = checkSpace(manifest.files.filter { journal.copiedAs(target(it), it) == null })

    fun run(): Summary {
        val waiting = ArrayDeque(manifest.files)
        val attempts = HashMap<RemoteFile, Int>()
        waiting.removeAll { file -> (journal.copiedAs(target(file), file) != null && isStillThere(file)).also { if (it) countDone(file.size) { alreadyThere++ } } }
        checkSpace(waiting)
        show(force = true)

        var lastContact = System.nanoTime()
        var pause = firstPauseMillis
        while (waiting.isNotEmpty()) {
            val before = received to progress.filesDone
            try {
                pairing.connect().use { open ->
                    link = open
                    if (cancelled.get()) throw CancelledException()
                    progress = progress.copy(reconnecting = false)
                    show(force = true)
                    while (waiting.isNotEmpty()) copyBatch(open, waiting, attempts)
                }
            } catch (e: NotPairedException) {
                throw e
            } catch (e: StorageException) {
                throw e.cause as IOException
            } catch (e: IOException) {
                if (cancelled.get()) throw CancelledException()
                if (before != received to progress.filesDone) {
                    lastContact = System.nanoTime()
                    pause = firstPauseMillis
                }
                if (System.nanoTime() - lastContact > patienceMillis * 1_000_000) throw ConnectionLostException(e)
                meter.reset()
                progress = progress.copy(reconnecting = true, bytesPerSecond = 0)
                show(force = true)
                Thread.sleep(pause)
                pause = minOf(pause * 2, 10_000)
            } finally {
                link = null
            }
        }
        try {
            pairing.connect().use { it.finished() }
        } catch (_: IOException) {
            // Everything is copied. The old phone only misses the good news.
        }
        show(force = true)
        return Summary(copied, alreadyThere, renamed, failures.toList(), written.toList())
    }

    private fun target(file: RemoteFile) = "${manifest.roots[file.root].target}/${file.path}"

    private fun isStillThere(file: RemoteFile): Boolean {
        val target = target(file)
        val path = target.substringBeforeLast('/') + "/" + journal.copiedAs(target, file)
        return tree.stat(path)?.size == file.size
    }

    private fun checkSpace(files: Collection<RemoteFile>) {
        val free = tree.freeBytes() ?: return
        val needed = files.sumOf { it.size } - files.sumOf { file -> usablePart(target(file), file) }
        if (needed + SPACE_MARGIN > free) throw NotEnoughSpaceException(needed + SPACE_MARGIN, free)
    }

    private fun checkRoom(needed: Long) {
        val free = tree.freeBytes() ?: return
        if (needed > free - SPACE_MARGIN) throw StorageException(NotEnoughSpaceException(needed, free))
    }

    private fun usablePart(target: String, file: RemoteFile): Long =
        if (!journal.wasStarted(target, file)) 0 else tree.stat(target + PART_SUFFIX)?.size?.takeIf { it <= file.size } ?: 0

    /** Files are asked for in groups, so that thousands of small ones do not each wait for an answer. */
    private fun copyBatch(link: SenderLink, waiting: ArrayDeque<RemoteFile>, attempts: HashMap<RemoteFile, Int>) {
        val batch = mutableListOf<SenderLink.Request>()
        var bytes = 0L
        while (waiting.isNotEmpty() && batch.size < Wire.MAX_BATCH && bytes < BATCH_BYTES) {
            if (cancelled.get()) throw CancelledException()
            val file = waiting.first()
            val settled = isSettled(link, file)
            waiting.removeFirst()
            if (settled) continue
            batch += SenderLink.Request(file, storage { usablePart(target(file), file) })
            bytes += file.size
        }
        if (batch.isEmpty()) return
        // Until a file is finished it belongs in the queue. A lost connection then simply asks again.
        val unfinished = batch.map { it.file }.toMutableList()
        try {
            link.fetch(batch) { request, incoming ->
                val file = request.file
                if (incoming == null) {
                    fail(file, Problem.GONE)
                } else {
                    val before = progress.bytesDone
                    val complete = try {
                        receive(file, request.offset, incoming)
                    } catch (e: IOException) {
                        progress = progress.copy(bytesDone = before) // It is counted again when it comes back.
                        throw e
                    }
                    if (!complete) {
                        progress = progress.copy(bytesDone = before)
                        val count = (attempts[file] ?: 0) + 1
                        attempts[file] = count
                        if (count < MAX_ATTEMPTS) waiting.addLast(file) else fail(file, Problem.DAMAGED)
                    }
                }
                unfinished -= file
            }
        } finally {
            unfinished.asReversed().forEach(waiting::addFirst)
        }
    }

    /** True when there is nothing to copy: the same file is here, or something is in the way. */
    private fun isSettled(link: SenderLink, file: RemoteFile): Boolean {
        val target = target(file)
        if (storage { tree.stat(target) } == null) return false
        val files = manifest.roots[file.root].kind == Kind.FILES
        val candidates = if (files) listOf(target) + numberedNames(target).takeWhile { tree.stat(it) != null } else listOf(target)
        val sameSize = candidates.filter { path -> tree.stat(path)?.let { !it.isDirectory && it.size == file.size } == true }
        if (sameSize.isNotEmpty()) {
            val hash = link.hash(file)
            val same = hash?.let { sameSize.firstOrNull { path -> storage { tree.hash(path).digest() }.contentEquals(hash) } }
            if (same != null) {
                // Ours stays ours. Anything else was here before and must never be replaced later.
                if (!isUntouchedCopy(target)) journal.matched(target, file, same.substringAfterLast('/'))
                countDone(file.size) { alreadyThere++ }
                return true
            }
        }
        if (files) return false // it gets another name
        if (isUntouchedCopy(target)) return false // a newer version takes its place
        fail(file, Problem.ALREADY_THERE)
        return true
    }

    /** True when WaMove wrote the file at this place and nobody changed it since. */
    private fun isUntouchedCopy(target: String): Boolean {
        val hash = journal.hashOfOurs(target) ?: return false
        return tree.stat(target)?.isDirectory == false && storage { tree.hash(target).digest() }.toHex() == hash
    }

    /** False when what arrived is not what was sent. */
    private fun receive(file: RemoteFile, asked: Long, incoming: SenderLink.Incoming): Boolean {
        val target = target(file)
        val part = target + PART_SUFFIX
        val folder = target.substringBeforeLast('/')
        // The file may have changed since the list was made. Then this is the newer version.
        val current = file.copy(size = incoming.size, modified = incoming.modified)
        if (current.size > file.size) checkRoom(current.size)
        val digest = MessageDigest.getInstance("SHA-256")
        var length = 0L
        val out = storage {
            if (folders.add(folder)) tree.createFolders(folder)
            if (incoming.offset > 0 && incoming.offset == asked) {
                tree.hash(part, asked, digest)
                length = asked
                count(asked)
                tree.openAppend(part)
            } else {
                if (tree.stat(part) != null) tree.deleteFile(part)
                journal.start(target, current)
                tree.createFile(part)
            }
        }
        val hash = out.use {
            val result = incoming.read { data, count ->
                if (cancelled.get()) throw CancelledException()
                storage { out.write(data, 0, count) }
                digest.update(data, 0, count)
                length += count
                received += count
                count(count.toLong())
            }
            storage { settle(out, length) }
            result
        }
        if (hash == null || !hash.contentEquals(digest.digest())) {
            storage { tree.deleteFile(part) }
            return false
        }
        val name = storage { putInPlace(file, target, part) } ?: return true
        tree.setModified("$folder/$name", current.modified)
        journal.finish(target, current, name, hash)
        written += "$folder/$name"
        copied++
        progress = progress.copy(filesDone = progress.filesDone + 1)
        show()
        return true
    }

    private fun settle(out: OutputStream, length: Long) {
        out.flush()
        if (length >= SYNC_FROM) (out as? FileOutputStream)?.fd?.sync()
    }

    /** Returns the name used, or null when a WhatsApp file that is not ours is in the way. */
    private fun putInPlace(file: RemoteFile, target: String, part: String): String? {
        val own = target.substringAfterLast('/')
        // Only a file from an earlier round of this transfer may be replaced, and only by its newer version.
        if (manifest.roots[file.root].kind == Kind.WHATSAPP && tree.stat(target) != null) {
            if (!isUntouchedCopy(target)) {
                tree.deleteFile(part)
                failures += Failure(target, Problem.ALREADY_THERE)
                progress = progress.copy(filesDone = progress.filesDone + 1)
                return null
            }
            tree.deleteFile(target)
        }
        val name = when {
            tree.stat(target) == null -> own
            else -> numberedNames(target).first { tree.stat(it) == null }.substringAfterLast('/').also { renamed++ }
        }
        if (!tree.rename(part, name)) throw IOException("Could not rename $part")
        return name
    }

    private fun fail(file: RemoteFile, problem: Problem) {
        failures += Failure(target(file), problem)
        countDone(file.size) {}
    }

    private fun countDone(bytes: Long, also: () -> Unit) {
        also()
        progress = progress.copy(filesDone = progress.filesDone + 1, bytesDone = progress.bytesDone + bytes)
        show()
    }

    private fun count(bytes: Long) {
        progress = progress.copy(bytesDone = progress.bytesDone + bytes)
        show()
    }

    private fun show(force: Boolean = false) {
        val now = System.nanoTime()
        if (!force && now - lastShown < 200_000_000) return
        lastShown = now
        progress = progress.copy(bytesPerSecond = if (progress.reconnecting) 0 else meter.bytesPerSecond(progress.bytesDone))
        onProgress(progress)
    }

    /** Marks errors of this phone's own storage. Connecting again would not cure them. */
    private class StorageException(cause: IOException) : IOException(cause)

    private inline fun <T> storage(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw StorageException(e)
    }

    companion object {
        const val SPACE_MARGIN = 200L shl 20
        private const val BATCH_BYTES = 16L shl 20
        private const val SYNC_FROM = 1L shl 20
        private const val MAX_ATTEMPTS = 3

        /** "a.jpg" gives "a (1).jpg", "a (2).jpg" and so on. */
        fun numberedNames(path: String): Sequence<String> {
            val folder = path.substringBeforeLast('/', "")
            val name = path.substringAfterLast('/')
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            val prefix = if (folder.isEmpty()) "" else "$folder/"
            return generateSequence(1) { it + 1 }.map { "$prefix${name.take(dot)} ($it)${name.drop(dot)}" }
        }
    }
}
