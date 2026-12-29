package app.wamove.core

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatExportTest {
    private fun parse(text: String) = ChatExport.parse(text.trimIndent().lineSequence())

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0) = LocalDateTime.of(year, month, day, hour, minute, second)

    private fun first(line: String) = parse(line).messages.single()

    @Test fun `reads the usual date formats`() {
        val time = at(2026, 12, 28, 22, 5)
        for (line in listOf(
            "28/12/2026, 22:05 - Dana: hi", "28.12.26, 22:05 - Dana: hi", "12/28/26, 10:05 PM - Dana: hi", "12/28/26, 10:05\u202fPM - Dana: hi",
            "2026-12-28, 22:05 - Dana: hi", "28/12/2026, 10:05 p.m. - Dana: hi", "[28/12/2026, 22:05:00] Dana: hi",
            "\u200e[12/28/26, 10:05:00\u202fPM] Dana: hi", "28.12.2026, 10:05 אחה״צ - Dana: hi", "28.12.2026 22:05 - Dana: hi",
        )) assertEquals(line, ChatMessage(time, "Dana", "hi"), first(line))
        assertEquals(at(2026, 12, 28, 0, 5), first("12/28/26, 12:05 AM - Dana: hi").time)
        assertEquals(at(2026, 12, 28, 12, 5), first("12/28/26, 12:05 PM - Dana: hi").time)
    }

    @Test fun `hebrew, several lines and invisible marks`() {
        val chat = parse(
            """
            28.12.2026, 10:05 - ‏דנה כהן: שלום
            מה שלומך?

            10:30 זה בסדר
            28.12.2026, 10:06 - ‎+972 50-123-4567: ‎<המדיה לא נכללה>
            """,
        ).messages
        assertEquals(2, chat.size)
        assertEquals("דנה כהן", chat[0].sender)
        assertEquals("שלום\nמה שלומך?\n\n10:30 זה בסדר", chat[0].text)
        assertEquals("+972 50-123-4567", chat[1].sender)
        assertEquals("<המדיה לא נכללה>", chat[1].text)
    }

    @Test fun `one clear date settles the order for the whole file`() {
        val chat = parse("3/4/26, 10:00 - A: x\n3/25/26, 10:00 - A: y")
        assertEquals(at(2026, 3, 4, 10, 0), chat.messages[0].time)
        assertFalse(chat.orderGuessed)
    }

    @Test fun `without a clear date, time must not run backwards`() {
        // As day/month this would jump from 1 December back to 2 January.
        val chat = parse("1/11/26, 10:00 - A: x\n1/12/26, 10:00 - A: y\n2/1/26, 10:00 - A: z")
        assertEquals(at(2026, 1, 11, 10, 0), chat.messages[0].time)
        assertFalse(chat.orderGuessed)
        assertTrue(parse("3/4/26, 10:00 - A: x").orderGuessed)
        assertFalse(parse("3/3/26, 10:00 - A: x").orderGuessed)
    }

    @Test fun `notices have no sender, and text may contain colons and dates`() {
        assertNull(first("28/12/2026, 10:05 - Dana joined using this group's invite link").sender)
        assertEquals("see: 1/2/26, 10:00 - x", first("28/12/2026, 10:05 - Dana: see: 1/2/26, 10:00 - x").text)
        assertEquals("", first("28/12/2026, 10:05 - Dana:").text)
    }

    @Test fun `other text files give nothing`() {
        assertTrue(parse("Shopping\n- milk\n28/12 bread").messages.isEmpty())
        assertTrue(ChatExport.parse(emptySequence()).messages.isEmpty())
    }

    @Test fun `chat names`() {
        for (name in listOf("WhatsApp Chat with Dana.txt", "WhatsApp Chat - Dana.zip", "צ'אט WhatsApp עם Dana.txt", "WhatsApp Chat with Dana (1).txt", "Dana.txt"))
            assertEquals(name, "Dana", ChatExport.chatName(name))
        assertEquals("_chat", ChatExport.chatName("_chat.txt"))
    }

    @Test fun `merges two phones by time without repeating shared messages`() {
        fun m(minute: Int, sender: String, text: String, second: Int = 0) = ChatMessage(at(2026, 1, 1, 10, minute, second), sender, text)
        val old = listOf(m(1, "Dana", "hi"), m(2, "Me", "ok"), m(2, "Me", "ok"), m(3, "Dana", "only  old"))
        val new = listOf(m(2, "Me", "ok", 30), m(3, "Dana K", "only old"), m(4, "Me", "new"))

        assertEquals(old + m(4, "Me", "new"), ChatExport.merge(listOf(old, new)))
        assertEquals(old, ChatExport.merge(listOf(old, old)))
    }
}
