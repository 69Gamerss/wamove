package app.wamove.core

import java.io.IOException

data class Backup(val name: String, val size: Long, val modified: Long)

/** One WhatsApp folder on this phone. [newest] is null when no chat backup was made. */
data class WhatsAppFolder(val app: WhatsAppApp, val path: String, val newest: Backup?) {
    /** Older phones keep the folder at the top of the storage. New versions of WhatsApp look in Android/media. */
    val target get() = app.folders.first().let { if (path == it) it else "$it/$path" }

    fun toRoot() = SharedRoot(Kind.WHATSAPP, path, target)
}

const val STALE_BACKUP_MILLIS = 60 * 60 * 1000L

/** The WhatsApp folder in use: the one with the newest chat backup. Null when there is no data. */
fun StorageTree.findWhatsApp(app: WhatsAppApp): WhatsAppFolder? =
    app.folders.filter { stat(it)?.isDirectory == true && holdsFiles(it) }
        .map { WhatsAppFolder(app, it, newestBackup(it)) }
        .maxByOrNull { it.newest?.modified ?: -1 }

private fun StorageTree.newestBackup(folder: String): Backup? {
    val base = listOf(folder) + APP_FOLDER_NAMES.map { "$folder/$it" }
    val accounts = base.flatMap { list("$it/accounts").orEmpty().filter(Entry::isDirectory).map { account -> "$it/accounts/${account.name}" } }
    return (base + accounts).flatMap { list("$it/Databases").orEmpty() }
        .filter { !it.isDirectory && it.name.startsWith("msgstore") }
        .maxByOrNull { it.modified }?.let { Backup(it.name, it.size, it.modified) }
}

private val APP_FOLDER_NAMES = listOf("WhatsApp", "WhatsApp Business")

/**
 * True when this phone has WhatsApp files that [journal]'s transfer did not write, or that changed since.
 * Restoring over them could replace this phone's chats, so the user has to decide first.
 */
fun StorageTree.hasOtherWhatsAppData(app: WhatsAppApp, journal: Journal): Boolean =
    app.folders.any { folder -> stat(folder) != null && holdsFiles(folder, unreadable = true) { path, entry -> !journal.wrote(path, entry) } }

/** Empty folders and .nomedia markers, which WhatsApp makes on its own, do not count. */
/** [unreadable] is the answer when a folder cannot be opened. */
private fun StorageTree.holdsFiles(folder: String, unreadable: Boolean = false, counts: (String, Entry) -> Boolean = { _, _ -> true }): Boolean {
    val waiting = ArrayDeque(listOf(folder))
    while (waiting.isNotEmpty()) {
        val current = waiting.removeLast()
        val entries = list(current)
        if (entries == null && unreadable) return true
        for (entry in entries.orEmpty()) {
            val path = "$current/${entry.name}"
            if (entry.isDirectory) waiting += path else if (entry.size > 0 && entry.name != ".nomedia" && counts(path, entry)) return true
        }
    }
    return false
}

/**
 * Moves the new phone's own WhatsApp files to a safe place before others come in, and returns that place.
 * When Android refuses to move, everything is copied and compared first and only then removed.
 */
fun StorageTree.setAside(app: WhatsAppApp, stamp: String): String {
    for (folder in app.folders) if (stat(folder) != null) setAside(folder, "$SAVED_FOLDER/$stamp/$folder")
    return "$SAVED_FOLDER/$stamp"
}

private fun StorageTree.setAside(folder: String, place: String) {
    if (stat(place) != null) throw IOException("$place already exists")
    createFolders(place)
    val entries = list(folder) ?: throw IOException("Could not open $folder")
    val stubborn = entries.filter { !move("$folder/${it.name}", "$place/${it.name}") }
    if (stubborn.isNotEmpty()) {
        val files = stubborn.flatMap { filesBelow("$folder/${it.name}", it) }
        freeBytes()?.let { free ->
            val needed = files.sumOf { it.second.size } + Receiver.SPACE_MARGIN
            if (needed > free) throw NotEnoughSpaceException(needed, free)
        }
        for ((path, entry) in files) {
            val copy = place + path.removePrefix(folder)
            createFolders(copy.substringBeforeLast('/'))
            openRead(path).use { input -> createFile(copy).use { input.copyTo(it, 1 shl 18) } }
            if (!hash(path).digest().contentEquals(hash(copy).digest())) throw IOException("The saved copy of $path is not identical")
            setModified(copy, entry.modified)
        }
        for ((path, _) in files) if (!deleteFile(path)) throw IOException("Could not remove $path after saving it")
    }
}

const val SAVED_FOLDER = "WaMove/Saved WhatsApp"

private fun StorageTree.filesBelow(path: String, entry: Entry): List<Pair<String, Entry>> =
    if (!entry.isDirectory) {
        listOf(path to entry)
    } else {
        (list(path) ?: throw IOException("Could not open $path")).flatMap { filesBelow("$path/${it.name}", it) }
    }

data class FolderSize(val files: Int, val bytes: Long)

fun StorageTree.sizeOf(folder: String): FolderSize {
    var files = 0
    var bytes = 0L
    val waiting = ArrayDeque(listOf(folder))
    while (waiting.isNotEmpty()) {
        val current = waiting.removeLast()
        for (entry in list(current).orEmpty()) {
            if (isSkipped(Kind.FILES, entry.name)) continue
            if (entry.isDirectory) {
                waiting += "$current/${entry.name}"
            } else {
                files++
                bytes += entry.size
            }
        }
    }
    return FolderSize(files, bytes)
}
