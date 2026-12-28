package app.wamove.probe

import app.wamove.core.Check
import app.wamove.core.CheckResult
import app.wamove.core.Outcome
import app.wamove.core.Verdict
import app.wamove.core.WhatsAppApp
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeStateTest {
    private fun result(check: Check, outcome: Outcome, detail: String = "x") = CheckResult(WhatsAppApp.MESSENGER, check, outcome, detail)

    private fun after(vararg results: CheckResult, direction: Direction = Direction.WRITE, method: Method = Method.DIRECT) =
        ProbeState(access = true, finished = listOf(Finished(direction, method, results.toList(), LocalDateTime.of(2026, 12, 28, 10, 5))))

    @Test fun `says what to do next`() {
        assertNull(ProbeState().nextStep)
        assertEquals(R.string.next_done, after(result(Check.READ_BACK, Outcome.PASS)).nextStep)
        assertEquals(R.string.next_try_picker, after(result(Check.CREATE_FOLDER, Outcome.FAIL)).nextStep)
        assertEquals(R.string.next_both_refused, after(result(Check.CREATE_FOLDER, Outcome.FAIL), method = Method.PICKER).nextStep)
        assertEquals(R.string.next_no_space, after(result(Check.FREE_SPACE, Outcome.FAIL)).nextStep)
        assertEquals(
            R.string.next_left_behind,
            after(result(Check.WRITE_FILE, Outcome.FAIL), result(Check.CLEAN_UP, Outcome.FAIL)).nextStep,
        )
        assertEquals(R.string.next_no_backup, after(result(Check.FOLDER, Outcome.NOTE), direction = Direction.READ).nextStep)
    }

    @Test fun `checks need access or a picked folder, one at a time`() {
        assertFalse(ProbeState().canCheck)
        assertTrue(ProbeState(access = true).canCheck)
        assertTrue(ProbeState(method = Method.PICKER).canCheck)
        assertFalse(ProbeState(access = true, running = Direction.READ).canCheck)
    }

    @Test fun `the newest check of a direction counts`() {
        val first = after(result(Check.READ_BACK, Outcome.FAIL))
        val state = first.copy(finished = first.finished + after(result(Check.READ_BACK, Outcome.PASS)).finished)

        assertEquals(Verdict.WORKS, state.verdict(WhatsAppApp.MESSENGER, Direction.WRITE))
        assertEquals(Verdict.NOT_TESTED, state.verdict(WhatsAppApp.MESSENGER, Direction.READ))
    }

    @Test fun `report lists every check in plain lines`() {
        assertEquals(
            """
            Phone: Test
            
            Writing, folder picker, 2026-12-28 10:05
            FAIL WhatsApp, Create folder: Refused
            """.trimIndent(),
            report(listOf("Phone: Test"), after(result(Check.CREATE_FOLDER, Outcome.FAIL, "Refused"), method = Method.PICKER)),
        )
    }
}
