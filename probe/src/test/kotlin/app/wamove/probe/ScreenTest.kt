package app.wamove.probe

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.wamove.core.Check
import app.wamove.core.CheckResult
import app.wamove.core.Outcome
import app.wamove.core.WhatsAppApp
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Also writes one picture per state to probe/build/screens, for looking at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h1500dp-xhdpi")
class ScreenTest {
    @get:Rule val compose = createComposeRule()

    private val checked = mutableListOf<Direction>()

    private fun show(state: ProbeState, name: String? = null) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            WaMoveTheme { ProbeScreen(state, { report(listOf("WaMove Test 0.1", "Phone: Example One"), state) }, {}, { checked += it }, {}, {}, {}, {}) }
        }
        compose.mainClock.advanceTimeBy(600)
        if (name != null) compose.onRoot().captureRoboImage("build/screens/$name.png")
    }

    private fun result(app: WhatsAppApp, check: Check, outcome: Outcome, detail: String) = CheckResult(app, check, outcome, detail)

    private val read = Finished(
        Direction.READ, Method.DIRECT,
        listOf(
            result(WhatsAppApp.MESSENGER, Check.FOLDER, Outcome.PASS, "Found: Android/media/com.whatsapp"),
            result(WhatsAppApp.MESSENGER, Check.BACKUP_READ, Outcome.PASS, "Read 212.4 MB of 212.4 MB at 310 MB/s"),
            result(WhatsAppApp.BUSINESS, Check.FOLDER, Outcome.NOTE, "Not found: Android/media/com.whatsapp.w4b, WhatsApp Business"),
        ),
        LocalDateTime.of(2026, 12, 28, 10, 5),
    )
    private val refused = Finished(
        Direction.WRITE, Method.DIRECT,
        listOf(result(WhatsAppApp.MESSENGER, Check.CREATE_FOLDER, Outcome.FAIL, "Could not create Android/media/com.whatsapp")),
        LocalDateTime.of(2026, 12, 28, 10, 7),
    )

    @Test fun `without access the checks wait`() {
        show(ProbeState(), "start-en")
        compose.onNodeWithText("Check reading").assertIsNotEnabled()
        compose.onNodeWithText("Check writing").assertIsNotEnabled()
        compose.onNodeWithText("Allow file access").assertIsEnabled()
    }

    @Test fun `with access each button starts its own check`() {
        show(ProbeState(access = true))
        compose.onNodeWithText("Check reading").performClick()
        compose.onNodeWithText("Check writing").performClick()
        assertEquals(listOf(Direction.READ, Direction.WRITE), checked)
    }

    @Test fun `answers are read out per app and direction`() {
        show(ProbeState(access = true, finished = listOf(read, refused)), "refused-en")
        compose.onNodeWithContentDescription("WhatsApp, Read: Works").assertExists()
        compose.onNodeWithContentDescription("WhatsApp, Write: Failed").assertExists()
        compose.onNodeWithContentDescription("WhatsApp Business, Read: Nothing there").assertExists()
    }

    @Test fun `after a refusal the picker is offered next to the answer`() {
        show(ProbeState(access = true, finished = listOf(refused)))
        assertEquals(2, compose.onAllNodesWithText("Open folder picker").fetchSemanticsNodes().size)
        compose.onNodeWithText("Share report").assertExists()
    }

    @Test fun running() = show(ProbeState(access = true, running = Direction.READ, filesSoFar = 12345), "running-en")

    @Config(qualifiers = "iw-ldrtl-w360dp-h1500dp-xhdpi")
    @Test fun hebrew() = show(ProbeState(), "start-he")

    @Config(qualifiers = "iw-ldrtl-w360dp-h1500dp-night-xhdpi")
    @Test fun hebrewDark() = show(ProbeState(access = true, finished = listOf(read, refused)), "refused-he-dark")

    @Config(qualifiers = "iw-ldrtl-w320dp-h2600dp-xhdpi")
    @Test fun hebrewLargeText() {
        RuntimeEnvironment.setFontScale(1.8f)
        show(ProbeState(access = true, finished = listOf(read, refused)), "refused-he-large-text")
    }
}
