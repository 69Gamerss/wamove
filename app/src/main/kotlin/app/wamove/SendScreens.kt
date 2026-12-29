package app.wamove

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.wamove.core.STALE_BACKUP_MILLIS
import app.wamove.core.WhatsAppApp
import app.wamove.core.WhatsAppFolder
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.delay

@Composable
fun ChooseScreen(
    choices: Choices, now: Long, pickerNote: Int?,
    onToggle: (String) -> Unit, onOpenApp: (WhatsAppApp) -> Unit, onPickMedia: () -> Unit, onAddFolder: () -> Unit,
    onStart: () -> Unit, onBack: () -> Unit,
) {
    Page(
        stringResource(R.string.send_title), onBack,
        bottom = {
            if (choices.chosenBytes > 0) {
                Text(stringResource(R.string.chosen_size, size(choices.chosenBytes)), style = MaterialTheme.typography.bodyMedium)
                Gap(8)
            }
            MainButton(stringResource(R.string.show_code), enabled = !choices.loading && choices.roots().isNotEmpty(), onClick = onStart)
        },
    ) {
        if (choices.loading) {
            Body(stringResource(R.string.looking))
            Gap()
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Page
        }
        if (choices.blocked) {
            Problem(stringResource(R.string.blocked_folder))
            pickerNote?.let { Problem(stringResource(it), Modifier.padding(top = 8.dp)) }
            Gap()
            OutlinedButton(onPickMedia) { Text(stringResource(R.string.pick_folder)) }
            Gap()
        } else if (choices.whatsApps.isEmpty()) {
            Body(stringResource(R.string.no_whatsapp))
        }
        choices.whatsApps.forEach { WhatsAppChoice(it, choices, now, onToggle, onOpenApp) }
        if (choices.whatsApps.isNotEmpty()) {
            Gap()
            Body(stringResource(R.string.encrypted_note))
        }

        Section(stringResource(R.string.photos_and_files))
        choices.folders.forEach { path ->
            CheckRow(folderName(path), detail(choices, path), path in choices.chosen, { onToggle(path) })
        }
        choices.problem?.let { Problem(stringResource(it), Modifier.padding(vertical = 8.dp)) }
        Gap(8)
        OutlinedButton(onAddFolder) { Text(stringResource(R.string.add_folder)) }
    }
}

@Composable
private fun WhatsAppChoice(folder: WhatsAppFolder, choices: Choices, now: Long, onToggle: (String) -> Unit, onOpenApp: (WhatsAppApp) -> Unit) {
    val name = nameOf(folder.app)
    val backup = folder.newest
    val old = backup == null || now - backup.modified > STALE_BACKUP_MILLIS
    CheckRow(name, detail(choices, folder.path), folder.path in choices.chosen, { onToggle(folder.path) }) {
        Gap(4)
        if (backup == null) {
            Problem(stringResource(R.string.no_backup))
        } else {
            Text(stringResource(R.string.last_backup, date(backup.modified)), style = MaterialTheme.typography.bodyLarge)
            if (old) Problem(stringResource(R.string.stale_backup))
        }
    }
    if (old) {
        Body(stringResource(R.string.how_to_backup), Modifier.padding(start = 36.dp))
        FilledTonalButton({ onOpenApp(folder.app) }, Modifier.padding(start = 36.dp, top = 8.dp, bottom = 8.dp)) {
            Text(stringResource(R.string.open_app, name))
        }
    }
}

@Composable
private fun detail(choices: Choices, path: String): String =
    choices.sizes[path]?.let { stringResource(R.string.files_and_size, it.files, size(it.bytes)) } ?: stringResource(R.string.counting)

@Composable
fun folderName(path: String): String = when (path) {
    "DCIM" -> stringResource(R.string.folder_dcim)
    "Pictures" -> stringResource(R.string.folder_pictures)
    "Movies" -> stringResource(R.string.folder_movies)
    "Documents" -> stringResource(R.string.folder_documents)
    "Download" -> stringResource(R.string.folder_download)
    else -> path
}

@Composable
fun CodeScreen(state: SendState.Waiting, onRefresh: () -> Unit, onHotspot: () -> Unit, onBack: () -> Unit) {
    // A phone that goes dark cannot be scanned.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            onRefresh()
        }
    }
    Page(stringResource(R.string.code_title), onBack) {
        if (state.code == null) {
            Problem(stringResource(R.string.no_network))
        } else {
            QrCode(state.code)
            Gap(16)
            Body(stringResource(R.string.code_body))
        }
        Gap(24)
        when (state.hotspot) {
            is HotspotState.Open -> DoneLine(stringResource(R.string.hotspot_on))
            HotspotState.Opening -> {
                Body(stringResource(R.string.hotspot_opening))
                Gap()
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            else -> {
                if (state.hotspot == HotspotState.Refused) Problem(stringResource(R.string.hotspot_refused))
                else Body(stringResource(R.string.hotspot_offer))
                Gap()
                OutlinedButton(onHotspot) { Text(stringResource(R.string.open_hotspot)) }
            }
        }
    }
}

/** Always dark on white, also in dark mode: many scanners cannot read it the other way round. */
@Composable
private fun QrCode(text: String) {
    val bitmap = remember(text) { qrBitmap(text).asImageBitmap() }
    Image(
        bitmap, stringResource(R.string.code_description),
        Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.large).background(Color.White),
        filterQuality = FilterQuality.None,
    )
}

fun qrBitmap(text: String): Bitmap {
    val hints = mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.CHARACTER_SET to "UTF-8")
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    // Several pixels per dot, so that enlarging keeps all dots the same size.
    val scale = 12
    val side = matrix.width * scale
    val pixels = IntArray(side * side) { if (matrix[it % side / scale, it / side / scale]) 0xFF0F172A.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
}

@Composable
fun SendingScreen(state: SendState.Connected, onBack: () -> Unit) {
    Page(stringResource(R.string.send_connected, state.device), onBack, bottom = { StopButton(true, onBack) }) {
        if (state.lost) Problem(stringResource(R.string.send_lost)) else Body(stringResource(R.string.send_connected_body))
        Gap(24)
        Text(stringResource(R.string.sent_so_far, size(state.sent)), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        if (state.bytesPerSecond > 0) Body(stringResource(R.string.speed, size(state.bytesPerSecond)))
    }
}

@Composable
fun SentScreen(state: SendState.Finished, onDone: () -> Unit) {
    Page(stringResource(R.string.send_done), null, bottom = { MainButton(stringResource(R.string.done), onClick = onDone) }) {
        DoneLine(stringResource(R.string.sent_so_far, size(state.sent)))
        Gap(16)
        Body(stringResource(R.string.send_done_body))
    }
}
