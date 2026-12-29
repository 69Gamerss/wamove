package app.wamove.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

data class Entry(val name: String, val isDirectory: Boolean, val size: Long, val modified: Long)

/**
 * Shared storage, reached in one particular way. Paths are relative to the storage root and use '/',
 * for example "Android/media/com.whatsapp".
 */
interface StorageTree {
    /** True when deleting a folder that has something in it is refused by the system itself. */
    val refusesToDeleteFullFolders: Boolean

    /** False when [path] is outside what this access method can ever see. */
    fun reaches(path: String): Boolean

    /** Null when nothing is there, or when it is hidden from this app. Android does not say which. */
    fun stat(path: String): Entry?

    /** Null when the folder cannot be opened. */
    fun list(path: String): List<Entry>?

    fun openRead(path: String): InputStream

    fun createFolder(path: String): Boolean

    /** Fails when the file already exists. */
    fun createFile(path: String): OutputStream

    /** Adds to the end of a file that is already there. */
    fun openAppend(path: String): OutputStream

    fun rename(path: String, newName: String): Boolean

    /** Moves a file or folder without copying it. False when that is not possible or [to] exists. */
    fun move(from: String, to: String): Boolean

    /** False when this access method cannot set dates. */
    fun setModified(path: String, millis: Long): Boolean

    fun deleteFile(path: String): Boolean

    fun deleteEmptyFolder(path: String): Boolean

    /** Null when unknown. */
    fun freeBytes(): Long?
}

/** Creates [path] and every folder above it that is missing. */
fun StorageTree.createFolders(path: String) {
    val parts = path.split('/')
    for (depth in 1..parts.size) {
        val folder = parts.take(depth).joinToString("/")
        if (stat(folder)?.isDirectory == true) continue
        if (!createFolder(folder) && stat(folder)?.isDirectory != true) throw IOException("Could not create $folder")
    }
}

/** Plain file access. On Android 11 and later this needs All files access. */
class FileTree(private val root: File) : StorageTree {
    override val refusesToDeleteFullFolders = true

    private fun file(path: String): File {
        require(path.split('/').none { it == ".." }) { "Path leaves the storage root" }
        return File(root, path)
    }

    override fun reaches(path: String) = true

    override fun stat(path: String): Entry? = file(path).takeIf { it.exists() }?.toEntry()

    override fun list(path: String): List<Entry>? = file(path).listFiles()?.map { it.toEntry() }

    override fun openRead(path: String): InputStream = file(path).inputStream()

    override fun createFolder(path: String) = file(path).mkdir()

    override fun createFile(path: String): OutputStream {
        val file = file(path)
        if (!file.createNewFile()) throw IOException("The file already exists")
        return FileOutputStream(file)
    }

    override fun openAppend(path: String): OutputStream {
        if (!file(path).isFile) throw IOException("The file is not there")
        return FileOutputStream(file(path), true)
    }

    override fun rename(path: String, newName: String): Boolean {
        val target = File(file(path).parentFile, newName)
        return !target.exists() && file(path).renameTo(target)
    }

    override fun move(from: String, to: String) = !file(to).exists() && file(from).renameTo(file(to))

    override fun setModified(path: String, millis: Long) = file(path).setLastModified(millis)

    override fun deleteFile(path: String) = file(path).let { it.isFile && it.delete() }

    override fun deleteEmptyFolder(path: String) = file(path).let { it.isDirectory && it.delete() }

    override fun freeBytes(): Long? = root.usableSpace

    private fun File.toEntry() = Entry(name, isDirectory, length(), lastModified())
}
