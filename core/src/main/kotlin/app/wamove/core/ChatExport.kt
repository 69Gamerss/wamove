package app.wamove.core

import java.time.DateTimeException
import java.time.LocalDateTime

/** [sender] is null for notices such as "Dana joined". */
data class ChatMessage(val time: LocalDateTime, val sender: String?, val text: String)

/** [orderGuessed] is true when nothing in the file tells day and month apart. */
data class ParsedChat(val messages: List<ChatMessage>, val orderGuessed: Boolean)

/** Reads the text file that WhatsApp's "Export chat" makes, from Android or iPhone, in any language with these digits. */
object ChatExport {
    private const val MARKS = "\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff"
    private const val DATE = """(\d{1,4})[./-](\d{1,2})[./-](\d{1,4})"""
    private const val TIME = """(\d{1,2})[:.](\d{2})(?:[:.](\d{2}))?(?:\s?([^\d\s\]:-][^\d\]:-]{0,8}?))?"""
    private val ANDROID = Regex("""^$DATE,?\s+$TIME\s-\s(.*)$""")
    private val IPHONE = Regex("""^\[$DATE,?\s+$TIME]\s(.*)$""")
    private val AFTERNOON = Regex("""^(p\.?\s?m\.?|אחה.{1,2}צ|אחר הצהריים|בערב|בצהריים|בלילה)$""", RegexOption.IGNORE_CASE)
    private val MORNING = Regex("""^(a\.?\s?m\.?|לפנה.{1,2}צ|לפני הצהריים|בבוקר|לפנות בוקר)$""", RegexOption.IGNORE_CASE)

    private enum class Order { YEAR_FIRST, DAY_FIRST, MONTH_FIRST }

    private class Raw(val date: List<Int>, val hour: Int, val minute: Int, val second: Int, val text: StringBuilder) {
        val body get() = text.toString()
    }

    /** Throws [ArchiveFullException] as soon as there are more than [maxMessages]. */
    fun parse(lines: Sequence<String>, maxMessages: Int = Int.MAX_VALUE): ParsedChat {
        val raws = mutableListOf<Raw>()
        for (line in lines) {
            val clean = line.trimStart { it in "\u200e\u200f\ufeff" }
            val start = start(clean)
            if (start != null && raws.size >= maxMessages) throw ArchiveFullException()
            if (start != null) raws += start else raws.lastOrNull()?.let { it.text.append('\n').append(line) }
        }
        val (order, guessed) = order(raws)
        return ParsedChat(raws.mapNotNull { message(it, order) }, guessed && raws.isNotEmpty())
    }

    private fun start(line: String): Raw? {
        val spaced = line.replace('\u202f', ' ').replace('\u00a0', ' ')
        val parts = (IPHONE.find(spaced) ?: ANDROID.find(spaced))?.groupValues ?: return null
        val half = parts[7].filterNot { it in "\u200e\u200f" }.trim()
        val hour = parts[4].toInt()
        val hour24 = when {
            half.isEmpty() -> hour
            AFTERNOON.matches(half) -> if (hour < 12) hour + 12 else hour
            MORNING.matches(half) -> if (hour == 12) 0 else hour
            else -> return null
        }
        // Keep the text as it was written: the same number of characters from the end.
        val body = line.takeLast(parts[8].length)
        return Raw(parts.subList(1, 4).map(String::toInt), hour24, parts[5].toInt(), parts[6].toIntOrNull() ?: 0, StringBuilder(body))
    }

    private fun order(raws: List<Raw>): Pair<Order, Boolean> {
        if (raws.any { it.date[0] > 31 }) return Order.YEAR_FIRST to false
        if (raws.any { it.date[0] > 12 }) return Order.DAY_FIRST to false
        if (raws.any { it.date[1] > 12 }) return Order.MONTH_FIRST to false
        // Messages are written in order, so the reading with fewer steps back in time is the right one.
        val back = listOf(Order.DAY_FIRST, Order.MONTH_FIRST).associateWith { order ->
            raws.mapNotNull { time(it, order) }.zipWithNext().count { (a, b) -> b < a }
        }
        val day = back.getValue(Order.DAY_FIRST)
        val month = back.getValue(Order.MONTH_FIRST)
        return (if (month < day) Order.MONTH_FIRST else Order.DAY_FIRST) to (month == day && raws.any { it.date[0] != it.date[1] })
    }

    private fun time(raw: Raw, order: Order): LocalDateTime? {
        val (a, b, c) = raw.date
        val (year, month, day) = when (order) {
            Order.YEAR_FIRST -> Triple(a, b, c)
            Order.DAY_FIRST -> Triple(c, b, a)
            Order.MONTH_FIRST -> Triple(c, a, b)
        }
        return try {
            LocalDateTime.of(if (year < 100) 2000 + year else year, month, day, raw.hour, raw.minute, raw.second)
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun message(raw: Raw, order: Order): ChatMessage? {
        val time = time(raw, order) ?: return null
        val body = raw.body
        val end = body.indexOf(": ").let { if (it < 0 && body.endsWith(":")) body.length - 1 else it }
        val name = if (end in 1..100) clean(body.take(end)) else ""
        if (name.isEmpty() || '\n' in name) return ChatMessage(time, null, clean(body))
        return ChatMessage(time, name, clean(body.drop(end + 1)))
    }

    private val MARK = Regex("[$MARKS]")

    /** Without the invisible direction marks, which differ between phones. */
    private fun clean(text: String) = text.replace(MARK, "").trim()

    /** "WhatsApp Chat with Dana.txt" gives "Dana". */
    fun chatName(fileName: String): String {
        val base = fileName.replace(MARK, "").replace(Regex("""\.(txt|zip)$""", RegexOption.IGNORE_CASE), "").replace(Regex("""\s*\(\d+\)$"""), "")
        val name = base.replace(Regex("""^(WhatsApp Chat (with|-)|צ.?אט( ב-?)? ?WhatsApp( עם| -)?|צ.?אט WhatsApp עם)\s*""", RegexOption.IGNORE_CASE), "").trim()
        return name.ifEmpty { base.trim() }
    }

    /**
     * Puts exports of the same chat together. A message counts as the same when minute and text agree, because a contact
     * may be saved under another name on the other phone. Repeats inside one export are real and stay.
     */
    fun merge(exports: List<List<ChatMessage>>): List<ChatMessage> {
        val kept = HashMap<Pair<LocalDateTime, String>, Int>()
        val merged = mutableListOf<ChatMessage>()
        for (export in exports) {
            val seen = HashMap<Pair<LocalDateTime, String>, Int>()
            for (message in export) {
                val key = message.time.withSecond(0) to message.text.replace(Regex("""\s+"""), " ")
                val count = (seen[key] ?: 0) + 1
                seen[key] = count
                if (count > (kept[key] ?: 0)) {
                    kept[key] = count
                    merged += message
                }
            }
        }
        return merged.sortedBy { it.time.withSecond(0) } // Stable: within a minute, each export keeps its own order.
    }
}
