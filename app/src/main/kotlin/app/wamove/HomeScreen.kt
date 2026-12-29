package app.wamove

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun HomeScreen(update: UpdateState, onOpen: (Screen) -> Unit) {
    Page(stringResource(R.string.home_title), onBack = null) {
        Body(stringResource(R.string.home_body))
        Gap(24)
        val colors = MaterialTheme.colorScheme
        PhoneChoice(R.string.old_phone, R.string.old_phone_body, colors.primary, colors.onPrimary) { onOpen(Screen.OLD) }
        Gap()
        PhoneChoice(R.string.new_phone, R.string.new_phone_body, colors.secondaryContainer, colors.onSecondaryContainer) { onOpen(Screen.NEW) }
        Gap(28)
        HorizontalDivider()
        Line(stringResource(R.string.archive), stringResource(R.string.archive_home_body)) { onOpen(Screen.ARCHIVE) }
        HorizontalDivider()
        val news = (update as? UpdateState.Available)?.let { stringResource(R.string.update_available, it.version) }
        Line(stringResource(R.string.about), news) { onOpen(Screen.ABOUT) }
    }
}

@Composable
private fun PhoneChoice(title: Int, body: Int, color: Color, onColor: Color, onClick: () -> Unit) {
    Surface(onClick, Modifier.fillMaxWidth(), color = color, contentColor = onColor, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 22.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Gap(4)
            Text(stringResource(body), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun Line(title: String, detail: String?, onClick: () -> Unit) {
    Surface(onClick, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun AboutScreen(
    installed: String, state: UpdateState, progress: Float,
    onCheck: () -> Unit, onDownload: () -> Unit, onInstall: (UpdateState.Downloaded) -> Unit, onBack: () -> Unit,
) {
    Page(stringResource(R.string.about), onBack) {
        Text(stringResource(R.string.version, installed), style = MaterialTheme.typography.titleMedium)
        Gap()
        when (state) {
            UpdateState.Idle -> OutlinedButton(onCheck) { Text(stringResource(R.string.check_updates)) }
            UpdateState.Checking -> Body(stringResource(R.string.checking))
            UpdateState.UpToDate -> DoneLine(stringResource(R.string.up_to_date))
            UpdateState.CheckFailed -> {
                Problem(stringResource(R.string.check_failed))
                Gap()
                OutlinedButton(onCheck) { Text(stringResource(R.string.try_again)) }
            }
            is UpdateState.Available -> Panel {
                Text(stringResource(R.string.update_available, state.version), style = MaterialTheme.typography.titleMedium)
                state.whatsNew?.let {
                    Gap(8)
                    Body(it)
                }
                Gap()
                FilledTonalButton(onDownload) { Text(stringResource(R.string.download)) }
            }
            is UpdateState.Downloading -> {
                Body(stringResource(R.string.downloading))
                Gap()
                LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
            }
            is UpdateState.Downloaded -> {
                Body(stringResource(R.string.update_ready))
                Gap()
                FilledTonalButton({ onInstall(state) }) { Text(stringResource(R.string.update_install)) }
            }
            is UpdateState.Failed -> {
                Problem(stringResource(state.reason))
                Gap()
                OutlinedButton(onDownload) { Text(stringResource(R.string.try_again)) }
            }
        }
        Section(stringResource(R.string.privacy_title))
        Body(stringResource(R.string.privacy_body))
        Gap()
        Body(stringResource(R.string.not_affiliated))
    }
}
