package app.wamove

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.wamove.core.Backup
import app.wamove.core.Chat
import app.wamove.core.ChatMessage
import app.wamove.core.Failure
import app.wamove.core.FolderSize
import app.wamove.core.Hotspot
import app.wamove.core.Kind
import app.wamove.core.Problem as FileProblem
import app.wamove.core.Progress
import app.wamove.core.SharedRoot
import app.wamove.core.Summary
import app.wamove.core.WhatsAppApp
import app.wamove.core.WhatsAppFolder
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

/** Also writes one picture per state to app/build/screens, for looking at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h780dp-xhdpi")
class ScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun show(name: String, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { WaMoveTheme(content) }
        compose.mainClock.advanceTimeBy(600)
        compose.onRoot().captureRoboImage("build/screens/$name.png")
    }

    private val now = 1_798_600_000_000
    private val main = "Android/media/com.whatsapp"
    private val choices = Choices(
        loading = false,
        whatsApps = listOf(WhatsAppFolder(WhatsAppApp.MESSENGER, main, Backup("msgstore.db.crypt15", 200_000_000, now - 5 * 3_600_000))),
        folders = listOf("DCIM", "Pictures", "Download", "Music/Band"),
        sizes = mapOf(main to FolderSize(18_231, 7_400_000_000), "DCIM" to FolderSize(6_120, 31_000_000_000), "Pictures" to FolderSize(911, 840_000_000)),
        chosen = setOf(main, "DCIM"),
    )

    @Composable private fun Choose(choices: Choices, onToggle: (String) -> Unit = {}) = ChooseScreen(choices, now, null, onToggle, {}, {}, {}, {}, {})

    private val conflict = Conflict(WhatsAppApp.MESSENGER, Backup("a", 1, now - 86_400_000), Backup("b", 1, now))
    private val offer = Offer(
        "Galaxy S21",
        listOf(
            OfferItem(SharedRoot(Kind.WHATSAPP, main, main), WhatsAppApp.MESSENGER, 18_231, 7_400_000_000, Backup("b", 1, now)),
            OfferItem(SharedRoot(Kind.FILES, "DCIM", "DCIM"), null, 6_120, 31_000_000_000, null),
        ),
        listOf(conflict), 90_000_000_000, 0,
    )

    @Composable private fun Review(state: ReceiveState.Review, onChoose: (WhatsAppApp, Choice) -> Unit = { _, _ -> }) =
        ReviewScreen(state, { false }, null, onChoose, {}, {}, {}, {})

    private val finished = ReceiveState.Finished(
        Summary(24_000, 340, 12, listOf(Failure("DCIM/Camera/IMG_2041.jpg", FileProblem.GONE)), emptyList()),
        listOf(WhatsAppApp.MESSENGER), "WaMove/Saved WhatsApp/2026-12-30 10.05.00",
    )

    private val chat = Chat(
        "דנה", listOf(
            ChatMessage(LocalDateTime.of(2026, 12, 27, 21, 3), "דנה כהן", "שלום! מה שלומך?\nנתראה מחר ב-10:30"),
            ChatMessage(LocalDateTime.of(2026, 12, 28, 8, 1), "Noa", "Sure, see you at the station"),
            ChatMessage(LocalDateTime.of(2026, 12, 28, 8, 2), null, "Messages and calls are end-to-end encrypted."),
        ), 2, true,
    )

    @Test fun home() = show("home") { HomeScreen(UpdateState.Available("0.2", null)) {} }

    @Test fun access() = show("access") { AccessScreen(Role.OLD, Access(missing = Access.wanted(Role.OLD)), null, {}, {}, {}, {}) }

    @Config(qualifiers = "w360dp-h1300dp-xhdpi")
    @Test fun `choosing warns about an old backup`() {
        val toggled = mutableListOf<String>()
        show("choose") { Choose(choices) { toggled += it } }
        compose.onNodeWithText("This backup is over 1 hour old. Newer messages will not move.").assertExists()
        compose.onNodeWithText("Pictures").performClick()
        assertEquals(listOf("Pictures"), toggled)
        compose.onNodeWithText("Show the code").assertIsEnabled()
    }

    @Test fun `a fresh backup brings no warning`() {
        show("choose-fresh") { Choose(choices.copy(whatsApps = listOf(WhatsAppFolder(WhatsAppApp.MESSENGER, main, Backup("m", 1, now - 60_000))))) }
        compose.onNodeWithText("This backup is over 1 hour old. Newer messages will not move.").assertDoesNotExist()
    }

    @Test fun `nothing chosen, nothing to send`() {
        show("choose-nothing") { Choose(choices.copy(chosen = emptySet())) }
        compose.onNodeWithText("Show the code").assertIsNotEnabled()
    }

    @Test fun code() = show("code") { CodeScreen(SendState.Waiting("WAMOVE1|192.168.1.5|40123|" + "A".repeat(43) + "|" + "B".repeat(43)), {}, {}, {}) }

    @Test fun codeWithoutNetwork() = show("code-no-network") { CodeScreen(SendState.Waiting(null, HotspotState.Refused), {}, {}, {}) }

    @Test fun sending() = show("sending") { SendingScreen(SendState.Connected("Pixel 9", 4_200_000_000, 38_000_000)) {} }

    @Test fun scan() = show("scan") { ScanScreen(null, false, false, {}, {}, {}) {} }

    @Test fun joinByHand() = show("join-by-hand") { JoinScreen(ReceiveState.Joining(Hotspot("AndroidShare_4821", "k3x9mm2pqr7t"), true), {}, {}, {}) }

    @Config(qualifiers = "w360dp-h1400dp-xhdpi")
    @Test fun `own chats need a choice first`() {
        val chosen = mutableListOf<Choice>()
        show("review-conflict") { Review(ReceiveState.Review(offer)) { _, choice -> chosen += choice } }
        compose.onNodeWithText("Start copying").assertIsNotEnabled()
        compose.onNodeWithText("Keep this phone's chats").performScrollTo().performClick()
        assertEquals(listOf(Choice.KEEP), chosen)
    }

    @Test fun `after the choice it can start`() {
        show("review-decided") { Review(ReceiveState.Review(offer, mapOf(WhatsAppApp.MESSENGER to Choice.REPLACE))) }
        compose.onNodeWithText("Start copying").assertIsEnabled()
    }

    @Test fun reinstall() = show("reinstall") { ReinstallScreen(ReceiveState.Reinstall(listOf(WhatsAppApp.MESSENGER), "WaMove/Saved WhatsApp/2026-12-30 10.05.00"), {}, {}, {}, {}) }

    @Config(qualifiers = "iw-ldrtl-w360dp-h780dp-xhdpi")
    @Test fun reinstallHebrew() = show("he-reinstall") { ReinstallScreen(ReceiveState.Reinstall(listOf(WhatsAppApp.MESSENGER), "WaMove/Saved WhatsApp/2026-12-30 10.05.00"), {}, {}, {}, {}) }

    @Test fun copying() = show("copying") { CopyingScreen(ReceiveState.Copying(Progress(8_100, 24_351, 12_600_000_000, 38_400_000_000, 41_000_000))) {} }

    @Test fun reconnecting() = show("reconnecting") { CopyingScreen(ReceiveState.Copying(Progress(8_100, 24_351, 12_600_000_000, 38_400_000_000, 0, true))) {} }

    @Config(qualifiers = "w360dp-h1300dp-xhdpi")
    @Test fun finished() = show("finished") { FinishedScreen(finished, {}, {}) }

    @Test fun noSpace() = show("failed-space") { FailedScreen(ReceiveState.Failed(R.string.fail_space, true, 38_600_000_000, 12_000_000_000), {}, {}, {}) }

    @Test fun archiveEmpty() = show("archive-empty") { ArchiveScreen(Archive(loading = false), {}, {}, {}, {}) }

    @Test fun archive() = show("archive") { ArchiveScreen(Archive(loading = false, chats = listOf(chat), added = 1, refused = 1), {}, {}, {}, {}) }

    @Test fun `shared files are added only after a yes`() {
        val answers = mutableListOf<Boolean>()
        compose.setContent { WaMoveTheme { SharedDialog(Shared(List(7) { android.net.Uri.EMPTY }, listOf("WhatsApp Chat with דנה.txt"))) { answers += it } } }
        compose.onNodeWithText("WhatsApp Chat with דנה.txt\n+6", substring = true).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Add").performClick()
        assertEquals(listOf(false, true), answers)
    }

    @Test fun chat() = show("chat") { ChatScreen(chat, Archive(loading = false, chats = listOf(chat)), {}, {}, {}, {}) }

    @Test fun about() = show("about") { AboutScreen("0.1", UpdateState.Available("0.2", "Faster copying."), 0f, {}, {}, {}, {}) }

    @Config(qualifiers = "iw-ldrtl-w360dp-h780dp-xhdpi")
    @Test fun homeHebrew() = show("he-home") { HomeScreen(UpdateState.Idle) {} }

    @Config(qualifiers = "iw-ldrtl-w360dp-h1300dp-night-xhdpi")
    @Test fun chooseHebrewDark() = show("he-choose-dark") { Choose(choices) }

    @Config(qualifiers = "iw-ldrtl-w360dp-h1400dp-xhdpi")
    @Test fun reviewHebrew() = show("he-review") { Review(ReceiveState.Review(offer)) }

    @Config(qualifiers = "iw-ldrtl-w360dp-h1300dp-night-xhdpi")
    @Test fun finishedHebrewDark() = show("he-finished-dark") { FinishedScreen(finished, {}, {}) }

    @Config(qualifiers = "iw-ldrtl-w360dp-h780dp-xhdpi")
    @Test fun chatHebrew() = show("he-chat") { ChatScreen(chat, Archive(loading = false, chats = listOf(chat)), {}, {}, {}, {}) }

    @Config(qualifiers = "iw-ldrtl-w320dp-h1800dp-xhdpi")
    @Test fun chooseHebrewLargeText() {
        RuntimeEnvironment.setFontScale(1.8f)
        show("he-choose-large") { Choose(choices) }
    }

    @Config(qualifiers = "w320dp-h780dp-xhdpi")
    @Test fun copyingLargeText() {
        RuntimeEnvironment.setFontScale(1.8f)
        show("copying-large") { CopyingScreen(ReceiveState.Copying(Progress(8_100, 24_351, 12_600_000_000, 38_400_000_000, 41_000_000))) {} }
    }
}
