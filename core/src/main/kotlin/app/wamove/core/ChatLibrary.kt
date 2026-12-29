package app.wamove.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.util.zip.ZipInputStream

class Chat(val name: String, val messages: List<ChatMessage>, val exports: Int, val orderGuessed: Boolean)

/** The imported chat exports. They are kept as they came and put together again on every load. */
class ChatLibrary(private val folder: File) {
    /** Adds one exported .txt or .zip file. Returns the name of its chat, or null when it holds no chat. */
    fun add(fileName: String, input: InputStream): String? {
        if (!fileName.endsWith(".zip", ignoreCase = true)) return save(ChatExport.chatName(fileName), readText(input))
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                val name = entry.name.substringAfterLast('/')
                if (entry.isDirectory || !name.endsWith(".txt", ignoreCase = true)) continue
                // iPhones call every chat "_chat.txt". There the zip file has the name.
                val chat = ChatExport.chatName(if (name.equals("_chat.txt", ignoreCase = true)) fileName else name)
                save(chat, readText(zip))?.let { return it }
            }
        }
    }

    private fun readText(input: InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toString("UTF-8")
            if (out.size() + count > MAX_BYTES) throw IOException("The file is too large for a chat")
            out.write(buffer, 0, count)
        }
    }

    private fun save(chat: String, text: String): String? {
        if (ChatExport.parse(text.lineSequence()).messages.isEmpty()) return null
        val home = homeOf(chat) ?: newHome(chat)
        val bytes = text.toByteArray()
        val target = File(home, sha256(bytes).toHex() + ".txt") // The same export twice is one file.
        if (!target.exists()) {
            val part = File(home, "part")
            part.writeBytes(bytes)
            if (!part.renameTo(target)) throw IOException("Could not save the chat")
        }
        return chat
    }

    fun chats(): List<Chat> = homes().map { home ->
        val exports = exportsIn(home).map { file -> file.useLines(block = ChatExport::parse) }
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

    private fun newHome(chat: String): File {
        val home = File(folder, ByteArray(8).also { SecureRandom().nextBytes(it) }.toHex())
        if (!home.mkdirs()) throw IOException("Could not make a folder for the chat")
        File(home, NAME).writeText(chat)
        return home
    }

    private companion object {
        const val NAME = "name"
        const val MAX_BYTES = 100 shl 20
    }
}
