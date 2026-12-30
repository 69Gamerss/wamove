package app.wamove.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Runs on the old phone. It can list and read the folders in [roots] for one paired phone, and nothing else:
 * there is no request that writes, renames or deletes.
 */
class SendServer(
    private val tree: StorageTree,
    private val roots: List<SharedRoot>,
    private val device: Device,
    port: Int = 0,
    private val listener: Listener = object : Listener {},
    private val server: ServerSocket = ServerSocket(),
) : Closeable {
    interface Listener {
        fun onPaired(deviceName: String) {}
        fun onSent(bytes: Int) {}
        fun onConnectionLost() {}
        fun onFinished() {}
    }

    private val identity = Identity.create()
    private val token = random()
    private val lock = Any()

    /** Secrets handed out but not confirmed yet. One of them can become [session], once. */
    private val pending = mutableListOf<ByteArray>()
    private var session: ByteArray? = null

    init {
        server.reuseAddress = true
        server.bind(InetSocketAddress(port))
    }

    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val slots = Semaphore(MAX_CONNECTIONS)

    val port: Int get() = server.localPort

    fun pairingCode(addresses: List<String>, hotspot: Hotspot? = null) =
        PairingCode(addresses, port, token, identity.fingerprint, hotspot)

    fun start() {
        thread(name = "wamove-accept", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    continue
                }
                if (!slots.tryAcquire()) {
                    socket.close()
                    continue
                }
                open += socket
                // Added first, checked second: whichever way this meets close(), one of the two closes the socket.
                if (server.isClosed) socket.close()
                thread(name = "wamove-serve", isDaemon = true) {
                    try {
                        serve(socket)
                    } catch (_: IOException) {
                        // The connection is gone. The new phone connects again by itself.
                    } finally {
                        open -= socket
                        slots.release()
                        try {
                            socket.close()
                        } catch (_: IOException) {
                        }
                    }
                }
            }
        }
    }

    override fun close() {
        server.close()
        open.forEach { it.close() }
    }

    private fun serve(plain: Socket) {
        plain.soTimeout = Wire.HANDSHAKE_TIMEOUT
        plain.tcpNoDelay = true
        val socket = identity.context.socketFactory.createSocket(plain, plain.inetAddress.hostAddress, plain.port, true) as SSLSocket
        socket.useClientMode = false
        socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        socket.startHandshake()
        val input = DataInputStream(BufferedInputStream(socket.inputStream))
        val output = DataOutputStream(BufferedOutputStream(socket.outputStream, Wire.BUFFER))
        if (!admit(input, output)) return
        plain.soTimeout = Wire.IDLE_TIMEOUT
        plain.keepAlive = true
        try {
            while (true) {
                when (input.read()) {
                    Wire.LIST -> sendList(output)
                    Wire.HASH -> sendHash(input.readInt(), input.readUTF(), output)
                    Wire.FETCH -> sendFiles(input, output)
                    Wire.FINISHED -> listener.onFinished()
                    -1 -> return
                    else -> throw IOException("Unknown request")
                }
                output.flush()
            }
        } catch (e: IOException) {
            if (!server.isClosed) listener.onConnectionLost()
            throw e
        }
    }

    /**
     * The token from the QR code is good for one phone. That phone gets a secret of its own to come back with
     * after a dropped connection. The token ends when the phone confirms that it has the secret.
     */
    private fun admit(input: DataInputStream, output: DataOutputStream): Boolean {
        if (input.readInt() != Wire.MAGIC) return false
        val secret = input.readBytes(Wire.SECRET_BYTES)
        val name = input.readUTF().take(60)
        val answer = when {
            confirm(secret) -> Wire.ACCEPTED_SESSION
            synchronized(lock) { session == null } && MessageDigest.isEqual(token, secret) -> Wire.ACCEPTED_TOKEN
            else -> Wire.REFUSED
        }
        output.writeByte(answer)
        if (answer == Wire.ACCEPTED_TOKEN) {
            val fresh = random()
            synchronized(lock) { pending += fresh }
            output.write(fresh)
            output.flush()
            input.readByte()
            if (!confirm(fresh)) return false
        }
        output.flush()
        if (answer == Wire.REFUSED) return false
        listener.onPaired(name)
        return true
    }

    /** True for the one paired phone. The first pending secret to come back becomes the session and ends all others. */
    private fun confirm(secret: ByteArray): Boolean = synchronized(lock) {
        session?.let { return MessageDigest.isEqual(it, secret) }
        if (pending.none { MessageDigest.isEqual(it, secret) }) return false
        session = secret
        pending.clear()
        true
    }

    private fun sendList(output: DataOutputStream) {
        output.writeUTF(device.id)
        output.writeUTF(device.name)
        output.writeInt(roots.size)
        roots.forEach(output::writeRoot)
        var closed = 0
        roots.forEachIndexed { index, root ->
            val waiting = ArrayDeque(listOf(""))
            while (waiting.isNotEmpty()) {
                val folder = waiting.removeLast()
                val entries = tree.list(if (folder.isEmpty()) root.source else "${root.source}/$folder")
                if (entries == null) {
                    closed++
                    continue
                }
                for (entry in entries) {
                    val path = if (folder.isEmpty()) entry.name else "$folder/${entry.name}"
                    if (isSkipped(root.kind, entry.name) || !isSafePath(path)) continue
                    if (entry.isDirectory) {
                        waiting += path
                    } else {
                        output.writeByte(1)
                        output.writeInt(index)
                        output.writeUTF(path)
                        output.writeLong(entry.size)
                        output.writeLong(entry.modified)
                    }
                }
            }
        }
        output.writeByte(0)
        output.writeInt(closed)
    }

    /** Null for anything outside the offered folders. */
    private fun resolve(root: Int, path: String): String? =
        roots.getOrNull(root)?.takeIf { isSafePath(path) }?.let { "${it.source}/$path" }

    private fun working(output: DataOutputStream): () -> Unit {
        var last = System.nanoTime()
        return {
            if (System.nanoTime() - last > 2_000_000_000) {
                last = System.nanoTime()
                output.writeInt(Wire.WORKING)
                output.flush()
            }
        }
    }

    private fun sendHash(root: Int, path: String, output: DataOutputStream) {
        val hash = resolve(root, path)?.let { file ->
            reading { tree.hash(file, onBytes = working(output)).digest() }
        }
        output.writeInt(if (hash == null) Wire.ABORTED else Wire.END)
        if (hash != null) output.write(hash)
    }

    private class Wanted(val root: Int, val path: String, val offset: Long, val size: Long, val modified: Long)

    private fun sendFiles(input: DataInputStream, output: DataOutputStream) {
        val count = input.readInt()
        if (count !in 1..Wire.MAX_BATCH) throw IOException("Too many files at once")
        // Read all wishes first: answering while the other side still writes could block both.
        val wanted = List(count) { Wanted(input.readInt(), input.readUTF(), input.readLong(), input.readLong(), input.readLong()) }
        wanted.forEach { sendFile(it, output) }
    }

    private fun sendFile(wanted: Wanted, output: DataOutputStream) {
        val path = resolve(wanted.root, wanted.path)
        val now = path?.let(tree::stat)?.takeIf { !it.isDirectory }
        val file = if (now == null) null else reading { tree.openRead(path) }
        if (now == null || file == null) {
            output.writeByte(Wire.GONE)
            return
        }
        file.use {
            // A half copy of an older version of this file is worthless, so start over.
            val same = now.size == wanted.size && now.modified == wanted.modified
            val offset = if (same && wanted.offset in 0..now.size) wanted.offset else 0
            output.writeByte(Wire.OK)
            output.writeLong(offset)
            output.writeLong(now.size)
            output.writeLong(now.modified)
            val sent = send(file, offset, now.size, output)
            output.writeInt(if (sent == null) Wire.ABORTED else Wire.END)
            if (sent != null) output.write(sent)
        }
    }

    /** Hashes the part the other phone already has, sends the rest, and returns the hash of the whole file. */
    private fun send(file: InputStream, offset: Long, size: Long, output: DataOutputStream): ByteArray? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(Wire.BUFFER)
        val working = working(output)
        var skip = offset
        var left = size
        while (left > 0) {
            val room = minOf(if (skip > 0) skip else left, buffer.size.toLong()).toInt()
            val count = reading { file.read(buffer, 0, room) } ?: return null
            if (count < 0) return null // shorter than announced
            left -= count
            digest.update(buffer, 0, count)
            if (skip > 0) {
                skip -= count
                working()
            } else {
                output.writeInt(count)
                output.write(buffer, 0, count)
                listener.onSent(count)
            }
        }
        return digest.digest()
    }

    /** Keeps "this file cannot be read" apart from "the connection is gone", which stops everything. */
    private inline fun <T : Any> reading(block: () -> T): T? = try {
        block()
    } catch (e: IOException) {
        if (e is java.net.SocketException || e is javax.net.ssl.SSLException) throw e
        null
    } catch (_: SecurityException) {
        null
    }

    private fun random() = ByteArray(Wire.SECRET_BYTES).also { SecureRandom().nextBytes(it) }

    private companion object {
        const val MAX_CONNECTIONS = 8
    }
}
