package app.wamove.core

import java.io.IOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairingTest {
    @get:Rule val temp = TemporaryFolder()

    private val servers = mutableListOf<SendServer>()

    private fun server() = SendServer(FileTree(temp.root), emptyList(), Device("0123456789abcdef", "Old")).also { it.start(); servers += it }

    @After fun stop() = servers.forEach { it.close() }

    private fun SendServer.code() = pairingCode(listOf("127.0.0.1"))

    @Test fun `the code survives the trip through a QR code`() {
        val code = PairingCode(listOf("192.168.1.5", "10.0.0.2"), 40123, ByteArray(32) { 1 }, ByteArray(32) { 2 }, Hotspot("רשת|1", "p,w|d"))
        val read = PairingCode.parse(code.encode())!!
        assertEquals(code.addresses, read.addresses)
        assertEquals(40123, read.port)
        assertArrayEquals(code.token, read.token)
        assertArrayEquals(code.fingerprint, read.fingerprint)
        assertEquals(code.hotspot, read.hotspot)
    }

    @Test fun `other QR codes are not taken for ours`() {
        val good = PairingCode(listOf("192.168.1.5"), 40123, ByteArray(32), ByteArray(32)).encode()
        for (bad in listOf(
            "", "https://example.com", "WAMOVE1", good.dropLast(5), good.replace("40123", "99999"),
            good.replace("192.168.1.5", "evil.example"), good.replace("192.168.1.5", "300.1.1.1"), "$good|x", good.replace("WAMOVE1", "WAMOVE2"),
        )) assertNull(bad, PairingCode.parse(bad))
    }

    @Test fun `the token works once, the first phone can come back`() {
        val server = server()
        val first = Pairing(server.code(), "New")
        first.connect().use { it.manifest() }
        first.connect().use { it.manifest() }

        assertThrows(NotPairedException::class.java) { Pairing(server.code(), "Copycat").connect() }
        first.connect().use { it.manifest() }
    }

    @Test fun `of two phones racing with the same token only one gets in`() {
        val code = server().code()
        val phones = List(6) { Pairing(code, "p$it") }
        val inside = java.util.concurrent.CopyOnWriteArrayList<Pairing>()
        phones.map { phone ->
            kotlin.concurrent.thread {
                try {
                    phone.connect().use { it.manifest() }
                    inside += phone
                } catch (_: IOException) {
                }
            }
        }.forEach { it.join() }
        assertEquals(1, inside.size)
        // A loser that holds an unconfirmed secret cannot come back with it.
        assertEquals(1, phones.count { try { it.connect().use { link -> link.manifest() }; true } catch (_: IOException) { false } })
    }

    @Test fun `a wrong token is refused`() {
        val code = server().code()
        val wrong = PairingCode(code.addresses, code.port, ByteArray(32), code.fingerprint)
        assertThrows(NotPairedException::class.java) { Pairing(wrong, "x").connect() }
    }

    @Test fun `a phone with another certificate gets no token`() {
        val real = server().code()
        val other = server()
        val lured = PairingCode(real.addresses, other.port, real.token, real.fingerprint)
        val error = assertThrows(IOException::class.java) { Pairing(lured, "x").connect() }
        assertTrue(error.toString(), generateSequence<Throwable>(error) { it.cause }.any { "not the phone" in it.message.orEmpty() })
    }

    @Test fun `the next address is tried when one does not answer`() {
        val server = server()
        val code = server.pairingCode(listOf("127.0.0.2", "127.0.0.1"))
        Pairing(code, "x").connect().close()
    }

    @Test fun `unsafe paths are recognised`() {
        for (bad in listOf("", "/etc", "a//b", "../x", "a/../b", "a/..", "./a", "a\\..\\b", "a\u0000")) assertTrue(bad, !isSafePath(bad))
        for (good in listOf("a", "a/b.c", "..a/b..", "WhatsApp Images/תמונה.jpg")) assertTrue(good, isSafePath(good))
    }
}
