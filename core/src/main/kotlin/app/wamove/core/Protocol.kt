package app.wamove.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest

enum class Kind { WHATSAPP, FILES }

/** A folder the old phone offers. [target] is where it belongs on the new phone. */
data class SharedRoot(val kind: Kind, val source: String, val target: String)

/** The other phone chooses the names, so WhatsApp files may only go to WhatsApp and nothing else may go near it. */
internal fun SharedRoot.isAllowed(): Boolean = isSafePath(target) && when (kind) {
    Kind.WHATSAPP -> WhatsAppApp.entries.any { app ->
        target == app.folders.first() || target == "${app.folders.first()}/${app.folders.last()}"
    }
    Kind.FILES -> lettersOf(target.substringBefore('/')) !in setOf("android", "wamove")
}

/**
 * Android's storage ignores case and some invisible characters, so "Andr\u200Boid" can open "Android". Only the plain
 * letters are compared. That also turns away "Android 2", which is a small price.
 */
private fun lettersOf(name: String) =
    java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC).lowercase().filter { it in 'a'..'z' }

/** A file on the old phone. [path] is relative to its root. */
data class RemoteFile(val root: Int, val path: String, val size: Long, val modified: Long)

/** The phone the files come from. [id] is random, made once per installation. */
data class Device(val id: String, val name: String)

data class Manifest(val device: Device, val roots: List<SharedRoot>, val files: List<RemoteFile>, val closedFolders: Int)

/** The other phone turned this one away. Trying again does not help. */
class NotPairedException : IOException("The other phone did not accept this pairing code")

/** Paths come from the other phone, so they must not be able to point anywhere else. */
fun isSafePath(path: String): Boolean =
    path.isNotEmpty() && '\u0000' !in path && '\\' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

/** Leftovers of WaMove and, among photos, thumbnails and files that are in the trash or not finished. */
internal fun isSkipped(kind: Kind, name: String) = name.endsWith(PART_SUFFIX) || name.startsWith("wamove-probe-") ||
    kind == Kind.FILES && (name == ".thumbnails" || name.startsWith(".trashed-") || name.startsWith(".pending-"))

/** Leaves out folders that are inside another folder of the list, so that no file is sent twice. */
fun withoutNested(folders: Collection<String>): List<String> = folders.distinctBy { it.lowercase() }
    .filter { folder -> folders.none { folder.lowercase().startsWith("${it.lowercase()}/") } }

/** Folders the new phone would accept as ordinary files. */
fun canShare(folder: String) = SharedRoot(Kind.FILES, folder, folder).isAllowed()

const val PART_SUFFIX = ".wamove-part"

internal object Wire {
    const val MAGIC = 0x57414D31 // "WAM1"
    const val SECRET_BYTES = 32

    const val ACCEPTED_TOKEN = 1
    const val ACCEPTED_SESSION = 2
    const val REFUSED = 0

    const val LIST = 1
    const val HASH = 2
    const val FETCH = 3
    const val FINISHED = 4

    const val OK = 1
    const val GONE = 0

    // Chunk sizes above zero carry data. These two do not.
    const val END = 0
    const val ABORTED = -1

    /** Sent while the old phone hashes, so that the new phone knows it is still there. */
    const val WORKING = -2

    const val BUFFER = 256 * 1024
    const val MAX_BATCH = 64
    const val HANDSHAKE_TIMEOUT = 10_000
    const val READ_TIMEOUT = 30_000
    const val IDLE_TIMEOUT = 600_000
}

internal fun DataInputStream.readBytes(count: Int) = ByteArray(count).also(::readFully)

internal fun DataOutputStream.writeRoot(root: SharedRoot) {
    writeByte(root.kind.ordinal)
    writeUTF(root.source)
    writeUTF(root.target)
}

internal fun DataInputStream.readRoot(): SharedRoot {
    val kind = Kind.entries.getOrNull(readByte().toInt()) ?: throw IOException("Unknown kind of folder")
    return SharedRoot(kind, readUTF(), readUTF())
}

/** Hashes the first [limit] bytes of a file, or all of it. */
internal fun StorageTree.hash(
    path: String,
    limit: Long = Long.MAX_VALUE,
    digest: MessageDigest = MessageDigest.getInstance("SHA-256"),
    onBytes: () -> Unit = {},
): MessageDigest {
    openRead(path).use { input ->
        val buffer = ByteArray(Wire.BUFFER)
        var left = limit
        while (left > 0) {
            val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (count < 0) break
            digest.update(buffer, 0, count)
            left -= count
            onBytes()
        }
        if (limit != Long.MAX_VALUE && left > 0) throw IOException("The file became shorter")
    }
    return digest
}
