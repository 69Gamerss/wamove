package app.wamove.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket

/** The new phone's side of a pairing. Opens a [SenderLink] as often as needed. */
class Pairing(
    private val code: PairingCode,
    private val deviceName: String,
    private val newSocket: () -> Socket = ::Socket,
) {
    private var secret = code.token
    private val context = pinnedContext(code.fingerprint)

    /** Tries every address in the code. Throws [NotPairedException] when the old phone says no. */
    fun connect(): SenderLink {
        var last: IOException = IOException("No address")
        for (address in code.addresses) {
            try {
                return connect(address)
            } catch (e: NotPairedException) {
                throw e
            } catch (e: IOException) {
                last = e
            }
        }
        throw last
    }

    private fun connect(address: String): SenderLink {
        val plain = newSocket()
        try {
            plain.connect(InetSocketAddress(address, code.port), 5_000)
            plain.soTimeout = Wire.READ_TIMEOUT
            plain.tcpNoDelay = true
            val socket = context.socketFactory.createSocket(plain, address, code.port, true) as SSLSocket
            socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
            socket.startHandshake()
            val input = DataInputStream(BufferedInputStream(socket.inputStream, Wire.BUFFER))
            val output = DataOutputStream(BufferedOutputStream(socket.outputStream))
            output.writeInt(Wire.MAGIC)
            output.write(secret)
            output.writeUTF(deviceName.take(60))
            output.flush()
            when (input.readByte().toInt()) {
                Wire.ACCEPTED_SESSION -> Unit
                Wire.ACCEPTED_TOKEN -> {
                    secret = input.readBytes(Wire.SECRET_BYTES)
                    output.writeByte(1)
                    output.flush()
                }
                else -> throw NotPairedException()
            }
            return SenderLink(socket, input, output)
        } catch (e: IOException) {
            plain.close()
            throw e
        }
    }
}

/** One open connection to the old phone. */
class SenderLink internal constructor(
    private val socket: SSLSocket,
    private val input: DataInputStream,
    private val output: DataOutputStream,
) : Closeable {
    class Request(val file: RemoteFile, val offset: Long)

    fun manifest(onFile: (count: Int) -> Unit = {}): Manifest {
        output.writeByte(Wire.LIST)
        output.flush()
        val roots = List(input.readInt().also { if (it !in 0..1000) throw IOException("Bad list") }) { input.readRoot() }
        if (roots.any { !isSafePath(it.target) }) throw IOException("The other phone sent an unsafe folder name")
        val files = ArrayList<RemoteFile>()
        while (input.readByte().toInt() == 1) {
            val file = RemoteFile(input.readInt(), input.readUTF(), input.readLong(), input.readLong())
            if (file.root !in roots.indices || !isSafePath(file.path) || file.size < 0) {
                throw IOException("The other phone sent an unsafe file name")
            }
            files += file
            onFile(files.size)
        }
        return Manifest(roots, files, input.readInt())
    }

    fun hash(file: RemoteFile): ByteArray? {
        output.writeByte(Wire.HASH)
        output.writeInt(file.root)
        output.writeUTF(file.path)
        output.flush()
        while (true) {
            when (input.readInt()) {
                Wire.WORKING -> continue
                Wire.END -> return input.readBytes(32)
                else -> return null
            }
        }
    }

    /** One file of the answer. It must be read to the end with [read] before the next one can start. */
    inner class Incoming(val offset: Long, val size: Long, val modified: Long) {
        /** Returns the hash of the whole file, or null when the old phone could not read on. */
        fun read(onData: (ByteArray, Int) -> Unit): ByteArray? {
            val buffer = ByteArray(Wire.BUFFER)
            while (true) {
                val count = input.readInt()
                when {
                    count == Wire.WORKING -> continue
                    count == Wire.END -> return input.readBytes(32)
                    count == Wire.ABORTED -> return null
                    count !in 1..buffer.size -> throw IOException("Bad block")
                }
                input.readFully(buffer, 0, count)
                onData(buffer, count)
            }
        }
    }

    /** Calls [each] in order, with null for a file that is no longer there. */
    fun fetch(requests: List<Request>, each: (Request, Incoming?) -> Unit) {
        require(requests.size in 1..Wire.MAX_BATCH)
        output.writeByte(Wire.FETCH)
        output.writeInt(requests.size)
        for (request in requests) {
            output.writeInt(request.file.root)
            output.writeUTF(request.file.path)
            output.writeLong(request.offset)
            output.writeLong(request.file.size)
            output.writeLong(request.file.modified)
        }
        output.flush()
        for (request in requests) {
            val there = input.readByte().toInt() == Wire.OK
            each(request, if (there) Incoming(input.readLong(), input.readLong(), input.readLong()) else null)
        }
    }

    fun finished() {
        output.writeByte(Wire.FINISHED)
        output.flush()
    }

    override fun close() = socket.close()
}
