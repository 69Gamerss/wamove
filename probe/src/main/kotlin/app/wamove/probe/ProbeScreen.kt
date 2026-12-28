package app.wamove.probe

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.wamove.core.Verdict
import app.wamove.core.WhatsAppApp

@Composable
fun ProbeScreen(
    state: ProbeState,
    report: () -> String,
    onAllowAccess: () -> Unit,
    onCheck: (Direction) -> Unit,
    onOpenPicker: () -> Unit,
    onUseDirect: () -> Unit,
    onShare: (String) -> Unit,
    onCopy: (String) -> Unit,
) {
    val scroll = rememberScrollState()
    // The answer is at the top, the buttons are not.
    LaunchedEffect(state.finished.size) { if (state.finished.isNotEmpty()) scroll.animateScrollTo(0) }

    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.verticalScroll(scroll).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp)) {
                Text(
                    stringResource(R.string.title),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(20.dp))
                Answers(state)
                state.nextStep?.let { next ->
                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(next),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(Modifier.height(12.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // After a refusal the picker comes first, so sharing steps back.
                        if (next == R.string.next_try_picker) {
                            Button(onOpenPicker) { Text(stringResource(R.string.open_picker)) }
                            TextButton({ onShare(report()) }) { Text(stringResource(R.string.share_report)) }
                        } else {
                            Button({ onShare(report()) }) { Text(stringResource(R.string.share_report)) }
                        }
                        TextButton({ onCopy(report()) }) { Text(stringResource(R.string.copy_report)) }
                    }
                }

                Step(R.string.access_title) { AccessStep(state, onAllowAccess) }
                Step(R.string.check_title) { CheckStep(state, onCheck) }
                Step(R.string.picker_title) { PickerStep(state, onOpenPicker, onUseDirect) }
                Step(R.string.report) { Report(state, report) }
            }
        }
    }
}

/** The question of the whole app, answered per WhatsApp app and per direction. */
@Composable
private fun Answers(state: ProbeState) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            AnswerRow(state, WhatsAppApp.MESSENGER, R.string.whatsapp)
            HorizontalDivider()
            AnswerRow(state, WhatsAppApp.BUSINESS, R.string.whatsapp_business)
        }
    }
}

@Composable
private fun AnswerRow(state: ProbeState, app: WhatsAppApp, name: Int) {
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Text(stringResource(name), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Answer(stringResource(name), R.string.read, state.verdict(app, Direction.READ), Modifier.weight(1f))
            Answer(stringResource(name), R.string.write, state.verdict(app, Direction.WRITE), Modifier.weight(1f))
        }
    }
}

@Composable
private fun Answer(app: String, direction: Int, verdict: Verdict, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val (text, icon, color) = when (verdict) {
        Verdict.WORKS -> Triple(R.string.works, R.drawable.ic_works, colors.tertiary)
        Verdict.FAILED -> Triple(R.string.failed, R.drawable.ic_failed, colors.error)
        Verdict.NOTHING_THERE -> Triple(R.string.nothing_there, R.drawable.ic_none, colors.onSurface)
        Verdict.NOT_TESTED -> Triple(R.string.not_tested, null, colors.onSurfaceVariant)
    }
    val spoken = stringResource(R.string.cell_description, app, stringResource(direction), stringResource(text))
    Column(modifier.clearAndSetSemantics { contentDescription = spoken }) {
        Text(stringResource(direction), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (icon != null) Icon(painterResource(icon), null, Modifier.size(18.dp), tint = color)
            Text(stringResource(text), style = MaterialTheme.typography.titleSmall, color = color)
        }
    }
}

@Composable
private fun Step(title: Int, content: @Composable () -> Unit) {
    Spacer(Modifier.height(32.dp))
    Text(
        stringResource(title),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
    )
    Spacer(Modifier.height(8.dp))
    content()
}

@Composable
private fun Body(text: Int) = Text(
    stringResource(text),
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Problem(text: Int) = Text(
    stringResource(text),
    Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.error,
)

@Composable
private fun AccessStep(state: ProbeState, onAllowAccess: () -> Unit) {
    if (state.access) {
        Body(R.string.access_allowed)
        return
    }
    Body(if (android.os.Build.VERSION.SDK_INT >= 30) R.string.access_body else R.string.access_body_old)
    state.accessNote?.let { Problem(it) }
    Spacer(Modifier.height(12.dp))
    Button(onAllowAccess) { Text(stringResource(R.string.allow_access)) }
}

@Composable
private fun CheckStep(state: ProbeState, onCheck: (Direction) -> Unit) {
    PhoneCheck(R.string.old_phone, R.string.old_phone_body, R.string.check_reading, Direction.READ, state, onCheck)
    Spacer(Modifier.height(20.dp))
    PhoneCheck(R.string.new_phone, R.string.new_phone_body, R.string.check_writing, Direction.WRITE, state, onCheck)
}

@Composable
private fun PhoneCheck(name: Int, body: Int, button: Int, direction: Direction, state: ProbeState, onCheck: (Direction) -> Unit) {
    Text(stringResource(name), style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(4.dp))
    Body(body)
    Spacer(Modifier.height(12.dp))
    if (state.running == direction) {
        Text(
            if (direction == Direction.READ) stringResource(R.string.reading, state.filesSoFar) else stringResource(R.string.writing),
            style = MaterialTheme.typography.bodyLarge,
        )
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
    } else {
        FilledTonalButton({ onCheck(direction) }, enabled = state.canCheck) { Text(stringResource(button)) }
    }
}

@Composable
private fun PickerStep(state: ProbeState, onOpenPicker: () -> Unit, onUseDirect: () -> Unit) {
    val picked = state.method == Method.PICKER
    Body(if (picked) R.string.picker_active else R.string.picker_body)
    state.pickerNote?.let { Problem(it) }
    Spacer(Modifier.height(12.dp))
    if (picked) {
        OutlinedButton(onUseDirect, enabled = state.running == null) { Text(stringResource(R.string.use_direct)) }
    } else {
        OutlinedButton(onOpenPicker, enabled = state.running == null) { Text(stringResource(R.string.open_picker)) }
    }
}

@Composable
private fun Report(state: ProbeState, report: () -> String) {
    Body(R.string.report_privacy)
    if (state.finished.isEmpty()) return
    val text = remember(state.finished, state.access) { report() }
    // English text, so it reads left to right in Hebrew too.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        SelectionContainer(Modifier.padding(top = 16.dp)) {
            Text(text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
