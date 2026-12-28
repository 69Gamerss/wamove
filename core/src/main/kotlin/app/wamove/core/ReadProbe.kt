package app.wamove.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Finds out how much of WhatsApp's folder can be read. Never writes, renames or deletes. */
class ReadProbe(
    private val tree: StorageTree,
    zone: ZoneId = ZoneId.systemDefault(),
    private val nanoTime: () -> Long = System::nanoTime,
    private val onProgress: (files: Int) -> Unit = {},
) {
    private val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)

    fun run(app: WhatsAppApp): List<CheckResult> {
        val reachable = app.folders.filter(tree::reaches)
        if (reachable.isEmpty()) {
            return listOf(CheckResult(app, Check.FOLDER, Outcome.NOTE, "Outside the folder that was picked"))
        }
        val present = reachable.filter { tree.stat(it)?.isDirectory == true }
        if (present.isEmpty()) {
            return listOf(CheckResult(app, Check.FOLDER, Outcome.NOTE, "Not found: ${reachable.joinToString()}"))
        }
        return present.flatMap { check(app, it) }
    }

    private fun check(app: WhatsAppApp, folder: String): List<CheckResult> = buildList {
        fun add(check: Check, outcome: Outcome, detail: String) = add(CheckResult(app, check, outcome, detail))

        add(Check.FOLDER, Outcome.PASS, "Found: $folder")

        val walk = walk(folder)
        val sections = walk.sections.entries.joinToString { (name, total) ->
            "$name ${count(total.files, "file")} ${formatBytes(total.bytes)}"
        }
        add(
            Check.LISTING,
            if (walk.closedFolders > 0) Outcome.FAIL else Outcome.PASS,
            listOfNotNull(
                sections.ifEmpty { "Empty" },
                "${count(walk.closedFolders, "folder")} could not be opened".takeIf { walk.closedFolders > 0 },
                "stopped after ${WALK_LIMIT_SECONDS}s, so the totals are too low".takeIf { !walk.complete },
            ).joinToString("; "),
        )

        val backups = walk.backups.sortedByDescending { it.entry.modified }
        if (backups.isEmpty()) {
            add(Check.BACKUP_FOUND, Outcome.NOTE, "No msgstore file")
        } else {
            val shown = backups.take(5).joinToString { (_, entry) ->
                "${entry.name} ${formatBytes(entry.size)} ${date.format(Instant.ofEpochMilli(entry.modified))}"
            }
            add(Check.BACKUP_FOUND, Outcome.PASS, "${count(backups.size, "file")}, newest first: $shown")
            add(read(app, Check.BACKUP_READ, backups.first(), BACKUP_READ_LIMIT))
        }

        when (val media = walk.mediaSample) {
            null -> add(Check.MEDIA_READ, Outcome.NOTE, "No media file to read")
            else -> add(read(app, Check.MEDIA_READ, media, MEDIA_READ_LIMIT))
        }
    }

    private fun read(app: WhatsAppApp, check: Check, file: Found, limit: Long): CheckResult = try {
        val wanted = minOf(file.entry.size, limit)
        val start = nanoTime()
        var total = 0L
        tree.openRead(file.path).use { input ->
            val buffer = ByteArray(1 shl 20)
            while (total < wanted) {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), wanted - total).toInt())
                if (count < 0) break
                total += count
            }
        }
        val speed = formatSpeed(total, nanoTime() - start)
        if (total == wanted) {
            CheckResult(app, check, Outcome.PASS, "Read ${formatBytes(total)} of ${formatBytes(file.entry.size)} at $speed")
        } else {
            CheckResult(app, check, Outcome.FAIL, "Stopped after ${formatBytes(total)} of ${formatBytes(wanted)}")
        }
    } catch (e: Exception) {
        CheckResult(app, check, Outcome.FAIL, reason(e))
    }

    private fun walk(folder: String): Walk {
        val walk = Walk()
        val deadline = nanoTime() + WALK_LIMIT_SECONDS * 1_000_000_000L
        val open = ArrayDeque(listOf(folder))
        while (open.isNotEmpty()) {
            if (nanoTime() > deadline) {
                walk.complete = false
                break
            }
            val current = open.removeLast()
            val entries = tree.list(current)
            if (entries == null) {
                walk.closedFolders++
                continue
            }
            for (entry in entries) {
                val path = "$current/${entry.name}"
                if (entry.isDirectory) open += path else walk.add(section(folder, path), Found(path, entry))
            }
            onProgress(walk.files)
        }
        return walk
    }

    /** Databases, Backups, Media or Other, also for a second account under accounts/<number>. */
    private fun section(folder: String, path: String): String {
        val parts = path.removePrefix("$folder/").split('/').toMutableList()
        if (parts.first() in APP_FOLDERS) parts.removeAt(0)
        if (parts.first() == "accounts" && parts.size > 2) repeat(2) { parts.removeAt(0) }
        return parts.first().takeIf { it in SECTIONS && parts.size > 1 } ?: "Other"
    }

    private data class Found(val path: String, val entry: Entry)

    private class Total(var files: Int = 0, var bytes: Long = 0)

    private class Walk {
        val sections = sortedMapOf<String, Total>()
        val backups = mutableListOf<Found>()
        var mediaSample: Found? = null
        var files = 0
        var closedFolders = 0
        var complete = true

        fun add(section: String, file: Found) {
            files++
            sections.getOrPut(section, ::Total).apply {
                files++
                bytes += file.entry.size
            }
            if (section == "Databases" && file.entry.name.startsWith("msgstore")) backups += file
            if (section == "Media" && mediaSample == null && file.entry.size > 0) mediaSample = file
        }
    }

    private companion object {
        const val WALK_LIMIT_SECONDS = 60
        const val BACKUP_READ_LIMIT = 256L shl 20
        const val MEDIA_READ_LIMIT = 1L shl 20
        val APP_FOLDERS = setOf("WhatsApp", "WhatsApp Business")
        val SECTIONS = setOf("Databases", "Backups", "Media")
    }
}
