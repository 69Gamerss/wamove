package app.wamove.core

import java.util.Base64

data class Hotspot(val name: String, val password: String)

/** What the QR code on the old phone says. */
class PairingCode(
    val addresses: List<String>,
    val port: Int,
    val token: ByteArray,
    val fingerprint: ByteArray,
    val hotspot: Hotspot? = null,
) {
    fun encode(): String = listOfNotNull(
        PREFIX, addresses.joinToString(","), port.toString(), encode64(token), encode64(fingerprint),
        hotspot?.let { encode64(it.name.toByteArray()) }, hotspot?.let { encode64(it.password.toByteArray()) },
    ).joinToString("|")

    companion object {
        private const val PREFIX = "WAMOVE1"
        private val ADDRESS = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        /** Null when the text is not a complete WaMove code. */
        fun parse(text: String): PairingCode? {
            val parts = text.trim().split('|')
            if (parts[0] != PREFIX || (parts.size != 5 && parts.size != 7)) return null
            val addresses = parts[1].split(',')
            if (!addresses.all { it.matches(ADDRESS) && it.split('.').all { part -> part.toInt() <= 255 } }) return null
            val port = parts[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return try {
                val token = decode64(parts[3])
                val fingerprint = decode64(parts[4])
                if (token.size != 32 || fingerprint.size != 32) return null
                val hotspot = if (parts.size == 7) Hotspot(String(decode64(parts[5])), String(decode64(parts[6]))) else null
                PairingCode(addresses, port, token, fingerprint, hotspot)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun encode64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun decode64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
    }
}
