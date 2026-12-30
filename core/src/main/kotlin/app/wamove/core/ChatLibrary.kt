package app.wamove.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipInputStream

class Chat(val name: String, val messages: List<ChatMessage>, val exports: Int, val orderGuessed: Boolean)

/** Adding would make the archive larger than a phone can show. */
class ArchiveFullException : IOException("The archive is full")

/**
 * The imported chat exports. They are kept as they came and put together again on every load.
 * The limits are for all of them together, so that whatever was added can always be loaded, and deleted, again.
 */
class ChatLibrary(private val folder: File, private val maxBytes: Long = 40L shl 20, private val maxMessages: Int = 300_000) {
    /** Adds one exported .txt or .zip file. Returns the name of its chat, or null when it holds no chat. */
    fun add(fileName: String, input: InputStream): String? {
        if (!fileName.endsWith(".zip", ignoreCase = true)) return save(ChatExport.chatName(fileName), input)
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                val name = entry.name.substringAfterLast('/')
                if (entry.isDirectory || !name.endsWith(".txt", ignoreCase = true)) continue
                // iPhones call every chat "_chat.txt". There the zip file has the name.
                val chat = ChatExport.chatName(if (name.equals("_chat.txt", ignoreCase = true)) fileName else name)
                save(chat, zip)?.let { return it }
            }
        }
    }

    /** Goes through a file, so that a big or broken export cannot fill the memory. */
    private fun save(chat: String, input: InputStream): String? {
        folder.mkdirs()
        val part = File(folder, "part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val stored = homes().flatMap(::exportsIn)
            var size = stored.sumOf { it.length() }
            part.outputStream().use { out ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    if (size > maxBytes) throw ArchiveFullException()
                    digest.update(buffer, 0, count)
                    out.write(buffer, 0, count)
                }
            }
            val left = maxMessages - stored.sumOf(::messagesIn)
            val count = part.useLines { ChatExport.parse(it, left) }.messages.size
            if (count == 0) return null
            val target = File(homeOf(chat) ?: newHome(chat), "${digest.digest().toHex()}-$count.txt")
            // The same export twice is one file.
            if (!target.exists() && !part.renameTo(target)) throw IOException("Could not save the chat")
            return chat
        } finally {
            part.delete()
        }
    }

    fun chats(): List<Chat> = homes().map { home ->
        val exports = exportsIn(home).map { file -> file.useLines { ChatExport.parse(it) } }
        Chat(nameOf(home), ChatExport.merge(exports.map { it.messages }), exports.size, exports.any { it.orderGuessed })
    }.sortedByDescending { it.messages.lastOrNull()?.time }

    /** Gives a chat another name. When a chat with that name exists, the two become one. */
    fun rename(from: String, to: String) {
        val name = to.trim()
        val home = homeOf(from) ?: return
        if (name.isEmpty() || name == from) return
        val other = homeOf(name)
        if (other == null) {
            File(home, NAME).writeText(name)
        } else {
            for (file in exportsIn(home)) {
                val target = File(other, file.name)
                if (!target.exists() && !file.renameTo(target)) throw IOException("Could not combine the chats")
            }
            home.deleteRecursively()
        }
    }

    fun delete(name: String) {
        homeOf(name)?.deleteRecursively()
    }

    private fun homes() = folder.listFiles().orEmpty().filter { File(it, NAME).isFile }.sortedBy { it.name }

    private fun nameOf(home: File) = File(home, NAME).readText()

    private fun homeOf(chat: String) = homes().firstOrNull { nameOf(it) == chat }

    private fun exportsIn(home: File) = home.listFiles().orEmpty().filter { it.name.endsWith(".txt") }.sortedBy { it.name }

    /** The number is part of the name, so that adding does not read everything again. */
    private fun messagesIn(export: File) = export.name.substringAfterLast('-').removeSuffix(".txt").toIntOrNull() ?: 0

    private fun newHome(chat: String): File {
        val home = File(folder, ByteArray(8).also { SecureRandom().nextBytes(it) }.toHex())
        if (!home.mkdirs()) throw IOException("Could not make a folder for the chat")
        File(home, NAME).writeText(chat)
        return home
    }

    private companion object {
        const val NAME = "name"
    }
}
