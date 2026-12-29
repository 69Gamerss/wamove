package app.wamove

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.wamove.core.Backup
import app.wamove.core.Problem as FileProblem
import app.wamove.core.WhatsAppApp
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory

@Composable
fun ScanScreen(
    problem: Int?, camera: Boolean, cameraRefused: Boolean,
    onAllowCamera: () -> Unit, onSettings: () -> Unit, onBack: () -> Unit, viewfinder: @Composable () -> Unit,
) {
    Page(stringResource(R.string.scan_title), onBack) {
        Body(stringResource(R.string.scan_body))
        Gap(16)
        if (camera) {
            problem?.let {
                Problem(stringResource(it))
                Gap()
            }
            viewfinder()
        } else {
            Body(stringResource(R.string.camera_body))
            Gap()
            if (cameraRefused) {
                Problem(stringResource(R.string.camera_refused))
                Gap()
                OutlinedButton(onSettings) { Text(stringResource(R.string.open_settings)) }
            } else {
                FilledTonalButton(onAllowCamera) { Text(stringResource(R.string.allow_camera)) }
            }
        }
    }
}

@Composable
fun Viewfinder(onCode: (String) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val holder = androidx.compose.runtime.remember { arrayOfNulls<BarcodeView>(1) }
    AndroidView(
        factory = { context ->
            BarcodeView(context).apply {
                decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
                decodeContinuous { onCode(it.text) }
                holder[0] = this
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
            }
        },
        modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.large),
    )
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) holder[0]?.resume()
            if (event == Lifecycle.Event.ON_PAUSE) holder[0]?.pause()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            holder[0]?.pause()
        }
    }
}

@Composable
fun JoinScreen(state: ReceiveState.Joining, onWifiSettings: () -> Unit, onConnected: () -> Unit, onBack: () -> Unit) {
    if (!state.byHand) {
        Page(stringResource(R.string.joining), onBack) {
            Body(stringResource(R.string.joining_body))
            Gap()
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }
    Page(stringResource(R.string.join_by_hand), onBack, bottom = { MainButton(stringResource(R.string.connected_continue), onClick = onConnected) }) {
        Body(stringResource(R.string.join_by_hand_body))
        Gap(16)
        Panel {
            SelectionContainer {
                Column {
                    Fact(stringResource(R.string.network_name), state.hotspot.name)
                    Gap()
                    Fact(stringResource(R.string.network_password), state.hotspot.password)
                }
            }
        }
        Gap(16)
        OutlinedButton(onWifiSettings) { Text(stringResource(R.string.open_wifi)) }
    }
}

@Composable
private fun Fact(name: String, value: String) {
    Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.titleMedium)
}

@Composable
fun ConnectingScreen(state: ReceiveState.Connecting, onBack: () -> Unit) {
    Page(stringResource(R.string.connecting), onBack) {
        if (state.files > 0) Body(stringResource(R.string.files_found, state.files))
        Gap()
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
fun ReviewScreen(
    state: ReceiveState.Review, installed: (WhatsAppApp) -> Boolean, pickerNote: Int?,
    onChoose: (WhatsAppApp, Choice) -> Unit, onInstall: (WhatsAppApp) -> Unit, onPickMedia: () -> Unit, onStart: () -> Unit, onBack: () -> Unit,
) {
    val offer = state.offer
    val some = offer.items.any { it.files > 0 }
    Page(
        stringResource(R.string.review_title, offer.device), onBack,
        bottom = {
            if (!state.decided) {
                Text(stringResource(R.string.choose_first), style = MaterialTheme.typography.bodyMedium)
                Gap(8)
            }
            MainButton(stringResource(R.string.start_copying), enabled = some && state.decided && !state.needsPicker, onClick = onStart)
        },
    ) {
        if (state.needsPicker) {
            Problem(stringResource(R.string.blocked_folder))
            pickerNote?.let { Problem(stringResource(it), Modifier.padding(top = 8.dp)) }
            Gap()
            FilledTonalButton(onPickMedia) { Text(stringResource(R.string.pick_folder)) }
            Gap(20)
        }
        if (!some) {
            Problem(stringResource(R.string.review_nothing))
            return@Page
        }
        offer.conflicts.forEach { ConflictPanel(it, state.choices[it.app], onChoose) }
        offer.items.filter { it.files > 0 }.forEach { item ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(item.app?.let { nameOf(it) } ?: folderName(item.root.target), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.files_and_size, item.files, size(item.bytes)),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val app = item.app ?: return@Column
                Text(
                    if (item.backup == null) stringResource(R.string.no_backup) else stringResource(R.string.last_backup, date(item.backup.modified)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (item.backup == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.choices[app] == Choice.KEEP) return@Column
                Gap(4)
                val name = nameOf(app)
                if (installed(app)) {
                    Text(stringResource(R.string.installed_do_not_open, name), style = MaterialTheme.typography.bodyLarge)
                    if (state.choices[app] == null) Body(stringResource(R.string.installed_used))
                } else {
                    Text(stringResource(R.string.install_first, name), style = MaterialTheme.typography.bodyLarge)
                    Gap(8)
                    OutlinedButton({ onInstall(app) }) { Text(stringResource(R.string.install, name)) }
                }
            }
        }
        Gap()
        offer.free?.let { Body(stringResource(R.string.review_space, size(offer.bytes), size(it))) }
        if (offer.closedFolders > 0) Problem(stringResource(R.string.review_closed, offer.closedFolders), Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun ConflictPanel(conflict: Conflict, choice: Choice?, onChoose: (WhatsAppApp, Choice) -> Unit) {
    Panel {
        Text(stringResource(R.string.conflict_title, nameOf(conflict.app)), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Gap(8)
        Text(stringResource(R.string.conflict_body), style = MaterialTheme.typography.bodyLarge)
        Gap(8)
        Problem(stringResource(if (conflict.here == null) R.string.conflict_no_backup else R.string.conflict_loss))
        Gap()
        BackupFact(R.string.backup_here, conflict.here)
        Gap(8)
        BackupFact(R.string.backup_coming, conflict.coming)
        Gap()
        Column(Modifier.selectableGroup()) {
            Option(R.string.choose_keep, R.string.choose_keep_body, choice == Choice.KEEP) { onChoose(conflict.app, Choice.KEEP) }
            Option(R.string.choose_replace, R.string.choose_replace_body, choice == Choice.REPLACE) { onChoose(conflict.app, Choice.REPLACE) }
        }
    }
    Gap(16)
}

@Composable
private fun BackupFact(name: Int, backup: Backup?) =
    Fact(stringResource(name), if (backup == null) stringResource(R.string.none) else date(backup.modified))

@Composable
private fun Option(title: Int, body: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = SemanticsRole.RadioButton, onClick = onClick).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, null)
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun ReinstallScreen(
    state: ReceiveState.Reinstall, onAppInfo: (WhatsAppApp) -> Unit, onInstall: (WhatsAppApp) -> Unit, onContinue: () -> Unit, onBack: () -> Unit,
) {
    Page(
        stringResource(R.string.reinstall_title), onBack,
        bottom = { MainButton(stringResource(R.string.start_copying), enabled = state.waiting.isEmpty(), onClick = onContinue) },
    ) {
        DoneLine(stringResource(R.string.saved_in, state.saved))
        Gap(16)
        if (state.waiting.isEmpty()) {
            DoneLine(stringResource(R.string.reinstall_done))
            return@Page
        }
        Body(stringResource(R.string.reinstall_body))
        state.waiting.forEach { app ->
            val name = nameOf(app)
            Steps(stringResource(R.string.reinstall_remove, name), stringResource(R.string.reinstall_install, name), stringResource(R.string.reinstall_return))
            Gap(8)
            FilledTonalButton({ onAppInfo(app) }) { Text(stringResource(R.string.app_info, name)) }
            OutlinedButton({ onInstall(app) }) { Text(stringResource(R.string.install, name)) }
        }
    }
}

@Composable
private fun Steps(vararg steps: String) {
    Gap()
    steps.forEachIndexed { index, step ->
        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${index + 1}.", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(step, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
fun CopyingScreen(state: ReceiveState.Copying, onStop: () -> Unit) {
    val progress = state.progress
    val title = when {
        state.stopping -> R.string.stopping
        progress?.reconnecting == true -> R.string.reconnecting
        else -> R.string.copy_title
    }
    Page(stringResource(title), onStop, bottom = { StopButton(!state.stopping, onStop) }) {
        if (progress == null) {
            Body(stringResource(R.string.copy_preparing))
            Gap()
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Page
        }
        Text(
            stringResource(R.string.copy_amount, size(progress.bytesDone), size(progress.bytesTotal)),
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
        )
        Gap()
        LinearProgressIndicator(
            { if (progress.bytesTotal == 0L) 1f else progress.bytesDone.toFloat() / progress.bytesTotal }, Modifier.fillMaxWidth(),
        )
        Gap()
        if (progress.reconnecting) {
            Problem(stringResource(R.string.reconnecting_body))
        } else {
            Text(timeLeft(progress.secondsLeft), style = MaterialTheme.typography.bodyLarge)
            if (progress.bytesPerSecond > 0) Body(stringResource(R.string.speed, size(progress.bytesPerSecond)))
        }
        Body(stringResource(R.string.copy_files, progress.filesDone, progress.filesTotal))
        Gap(24)
        Body(stringResource(R.string.copy_body))
    }
}

@Composable
private fun timeLeft(seconds: Long?): String = when {
    seconds == null -> stringResource(R.string.left_unknown)
    seconds < 60 -> stringResource(R.string.left_under_minute)
    seconds < 3600 -> stringResource(R.string.left_minutes, (seconds / 60).toInt())
    else -> stringResource(R.string.left_hours, (seconds / 3600).toInt(), (seconds % 3600 / 60).toInt())
}

@Composable
fun FinishedScreen(state: ReceiveState.Finished, onOpenApp: (WhatsAppApp) -> Unit, onDone: () -> Unit) {
    val summary = state.summary
    Page(stringResource(R.string.finish_title), null, bottom = { MainButton(stringResource(R.string.done), onClick = onDone) }) {
        DoneLine(stringResource(R.string.finish_numbers, summary.copied, summary.alreadyThere, summary.renamed))
        if (summary.failures.isNotEmpty()) {
            Gap()
            Problem(stringResource(R.string.finish_failed, summary.failures.size))
            summary.failures.take(20).forEach {
                Text("${it.target}: ${stringResource(reason(it.problem))}", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
            }
            if (summary.failures.size > 20) Text(stringResource(R.string.finish_more, summary.failures.size - 20), style = MaterialTheme.typography.bodyMedium)
        }
        state.apps.forEach { app ->
            val name = nameOf(app)
            Section(stringResource(R.string.restore_title, name))
            Problem(stringResource(R.string.restore_no_uninstall, name))
            Steps(
                stringResource(R.string.restore_open, name), stringResource(R.string.restore_number), stringResource(R.string.restore_files),
                stringResource(R.string.restore_tap), stringResource(R.string.restore_encrypted),
            )
            Gap(8)
            FilledTonalButton({ onOpenApp(app) }) { Text(stringResource(R.string.open_app, name)) }
            Gap(16)
            Body(stringResource(R.string.restore_not_offered, name))
        }
        state.saved?.let {
            Gap(20)
            Body(stringResource(R.string.saved_in, it))
        }
    }
}

private fun reason(problem: FileProblem) = when (problem) {
    FileProblem.GONE -> R.string.problem_gone
    FileProblem.ALREADY_THERE -> R.string.problem_there
    else -> R.string.problem_unreadable
}

@Composable
fun FailedScreen(state: ReceiveState.Failed, onContinue: () -> Unit, onScanAgain: () -> Unit, onBack: () -> Unit) {
    Page(
        stringResource(R.string.fail_title), onBack,
        bottom = {
            if (state.canContinue) MainButton(stringResource(R.string.continue_), onClick = onContinue)
            else MainButton(stringResource(R.string.scan_again), onClick = onScanAgain)
        },
    ) {
        Problem(stringResource(state.message))
        if (state.needed > 0) {
            Gap()
            Body(stringResource(R.string.fail_space_numbers, size(state.needed), size(state.free)))
        }
    }
}
