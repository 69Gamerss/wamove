package app.wamove.core

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream

/**
 * Remembers on the new phone what was already copied, also after the app was closed.
 * One line per event, so a crash can only lose the last line.
 */
class Journal(private val file: File) : Closeable {
    private data class Version(val size: Long, val modified: Long)

    /** [hash] is empty when the file was here before and only happened to be identical. */
    private class Copy(val version: Version, val name: String, val hash: String)

    private val done = HashMap<String, Copy>()
    private val started = HashMap<String, Version>()
    private val out: java.io.Writer

    init {
        if (file.exists()) file.forEachLine(action = ::load)
        out = FileOutputStream(file, true).bufferedWriter()
        // A line cut off by a crash must not swallow the next one.
        out.write("\n")
        out.flush()
    }

    private fun load(line: String) {
        val parts = line.split('\t')
        if (parts.size != 7 || parts[6] != ".") return
        val version = Version(parts[1].toLongOrNull() ?: return, parts[2].toLongOrNull() ?: return)
        when (parts[0]) {
            "started" -> started[unescape(parts[3])] = version
            "done" -> done[unescape(parts[3])] = Copy(version, unescape(parts[4]), parts[5])
        }
    }

    /** The name this version of the file was saved under, or null if it was not copied yet. */
    @Synchronized
    fun copiedAs(target: String, file: RemoteFile): String? = done[target]?.takeIf { it.version == file.version() }?.name

    /** The SHA-256 of the file WaMove itself put at exactly this place, or null if it did not. */
    @Synchronized
    fun hashOfOurs(target: String): String? = done[target]?.takeIf { it.hash.isNotEmpty() && it.name == target.substringAfterLast('/') }?.hash

    /** True for a file this transfer put at [path], or is in the middle of, as long as nobody changed it. */
    @Synchronized
    fun wrote(path: String, entry: Entry): Boolean {
        if (path.endsWith(PART_SUFFIX)) return path.removeSuffix(PART_SUFFIX) in started
        val copy = done[path]?.takeIf { it.hash.isNotEmpty() } ?: return false
        return copy.version.size == entry.size && kotlin.math.abs(copy.version.modified - entry.modified) <= 2_000
    }

    @Synchronized
    fun wasStarted(target: String, file: RemoteFile) = started[target] == file.version()

    @Synchronized
    fun start(target: String, file: RemoteFile) {
        started[target] = file.version()
        write("started", file, target, "", "")
    }

    @Synchronized
    fun finish(target: String, file: RemoteFile, name: String, hash: ByteArray) = done(target, file, name, hash.toHex())

    /** The same file was here already, under [name]. */
    @Synchronized
    fun matched(target: String, file: RemoteFile, name: String) = done(target, file, name, "")

    private fun done(target: String, file: RemoteFile, name: String, hash: String) {
        started -= target
        done[target] = Copy(file.version(), name, hash)
        write("done", file, target, name, hash)
    }

    private fun write(event: String, file: RemoteFile, target: String, name: String, hash: String) {
        out.write("$event\t${file.size}\t${file.modified}\t${escape(target)}\t${escape(name)}\t$hash\t.\n")
        out.flush()
    }

    private fun RemoteFile.version() = Version(size, modified)

    private fun escape(text: String) = text.replace("%", "%25").replace("\t", "%09").replace("\n", "%0A").replace("\r", "%0D")

    private fun unescape(text: String) = text.replace("%0D", "\r").replace("%0A", "\n").replace("%09", "\t").replace("%25", "%")

    override fun close() = out.close()
}
