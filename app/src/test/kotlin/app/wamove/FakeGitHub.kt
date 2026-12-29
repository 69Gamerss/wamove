package app.wamove

import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A tiny local web server that answers like the releases pages of GitHub. */
class FakeGitHub : AutoCloseable {
    private class Answer(val head: String, val body: ByteArray)

    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val answers = HashMap<String, Answer>()
    val releases = "http://127.0.0.1:${socket.localPort}/releases"

    /** Every request as sent: first line plus headers. */
    val requests = CopyOnWriteArrayList<String>()

    init {
        thread(isDaemon = true) {
            try {
                while (true) socket.accept().use { client ->
                    val request = client.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.joinToString("\n")
                    requests += request
                    val answer = answers[request.split(' ').getOrNull(1)] ?: Answer("404 Not Found\r\nContent-Length: 0", ByteArray(0))
                    client.getOutputStream().run {
                        write("HTTP/1.1 ${answer.head}\r\nConnection: close\r\n\r\n".toByteArray())
                        if (!request.startsWith("HEAD")) write(answer.body)
                        flush()
                    }
                }
            } catch (_: SocketException) {
                // Closed at the end of the test.
            }
        }
    }

    fun latestIs(target: String) {
        answers["/releases/latest"] = Answer("302 Found\r\nLocation: https://github.com/x/y$target\r\nContent-Length: 0", ByteArray(0))
    }

    /** Offers an APK. [announced] is the size the server claims, which can differ from what it sends. */
    fun offer(version: String, apk: ByteArray, announced: Int = apk.size) {
        answers["/releases/download/v$version/WaMove-$version.apk"] = Answer("200 OK\r\nContent-Length: $announced", apk)
        text(version, "WaMove-$version.apk.sha256", MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) } + "  WaMove-$version.apk\n")
    }

    fun text(version: String, name: String, text: String) {
        val bytes = text.toByteArray()
        answers["/releases/download/v$version/$name"] = Answer("200 OK\r\nContent-Length: ${bytes.size}", bytes)
    }

    override fun close() = socket.close()
}
