package app.wamove.core

import java.util.Locale

/** Where each app keeps its shared files. Older phones may still use the second folder. */
enum class WhatsAppApp(val label: String, val packageName: String, val folders: List<String>) {
    MESSENGER("WhatsApp", "com.whatsapp", listOf("Android/media/com.whatsapp", "WhatsApp")),
    BUSINESS("WhatsApp Business", "com.whatsapp.w4b", listOf("Android/media/com.whatsapp.w4b", "WhatsApp Business")),
}

enum class Check(val label: String) {
    FOLDER("Folder"),
    LISTING("List all files"),
    BACKUP_FOUND("Find chat backup"),
    BACKUP_READ("Read chat backup"),
    MEDIA_READ("Read a media file"),
    FREE_SPACE("Free space"),
    CREATE_FOLDER("Create folder"),
    WRITE_FILE("Write test file"),
    RENAME("Rename test file"),
    READ_BACK("Read back and compare SHA-256"),
    KEEP_DATE("Keep file date"),
    CLEAN_UP("Remove test files"),
}

/** NOTE is neither good nor bad: nothing to test, or good to know. */
enum class Outcome { PASS, FAIL, NOTE }

/** [detail] ends up in the shared report, so it must never hold the name of a media file or chat. */
data class CheckResult(val app: WhatsAppApp, val check: Check, val outcome: Outcome, val detail: String)

enum class Verdict { NOT_TESTED, WORKS, FAILED, NOTHING_THERE }

/** Sums up the results of one app. "Works" needs a file that was really read or written. */
fun verdict(results: List<CheckResult>): Verdict = when {
    results.isEmpty() -> Verdict.NOT_TESTED
    results.any { it.outcome == Outcome.FAIL } -> Verdict.FAILED
    results.any { it.outcome == Outcome.PASS && it.check in PROOF } -> Verdict.WORKS
    else -> Verdict.NOTHING_THERE
}

private val PROOF = setOf(Check.BACKUP_READ, Check.MEDIA_READ, Check.READ_BACK)

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.ROOT, "%.2f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> String.format(Locale.ROOT, "%.1f MB", bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> String.format(Locale.ROOT, "%.1f KB", bytes / (1L shl 10).toDouble())
    else -> "$bytes bytes"
}

internal fun count(number: Int, noun: String) = "$number $noun${if (number == 1) "" else "s"}"

internal fun formatSpeed(bytes: Long, nanos: Long): String =
    String.format(Locale.ROOT, "%.0f MB/s", bytes / (1L shl 20).toDouble() / (nanos.coerceAtLeast(1) / 1e9))

/** The kind of error and its cause, without the file path that Android puts in front. */
internal fun reason(e: Exception): String {
    val cause = e.message?.substringAfterLast(": ")?.takeUnless { '/' in it }
    return listOfNotNull(e.javaClass.simpleName, cause).joinToString(": ")
}
