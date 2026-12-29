package app.wamove

import android.Manifest
import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** Says what each permission is for before Android asks. */
@Composable
fun AccessScreen(role: Role, access: Access, problem: Int?, onAllowFiles: () -> Unit, onAllowRest: () -> Unit, onSettings: () -> Unit, onBack: () -> Unit) {
    Page(
        stringResource(R.string.access_title), onBack,
        bottom = {
            if (!access.files) {
                MainButton(stringResource(R.string.allow_files), onClick = onAllowFiles)
            } else {
                MainButton(stringResource(R.string.allow_rest), onClick = onAllowRest)
            }
        },
    ) {
        problem?.let {
            Problem(stringResource(it))
            Gap()
            OutlinedButton(onSettings) { Text(stringResource(R.string.open_settings)) }
            Gap()
        }
        Reason(R.string.access_files, if (role == Role.OLD) R.string.access_files_old else R.string.access_files_new, access.files)
        val wanted = Access.wanted(role)
        if (Access.NETWORK in wanted) Reason(R.string.access_network, R.string.access_network_body, !access.networkMissing)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Reason(R.string.access_notifications, R.string.access_notifications_body, Manifest.permission.POST_NOTIFICATIONS !in access.missing)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Manifest.permission.ACCESS_MEDIA_LOCATION in wanted) {
            Reason(R.string.access_places, R.string.access_places_body, Manifest.permission.ACCESS_MEDIA_LOCATION !in access.missing)
        }
    }
}

@Composable
private fun Reason(title: Int, body: Int, allowed: Boolean) {
    Gap(8)
    Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
    Gap(4)
    if (allowed) DoneLine(stringResource(R.string.access_on)) else Body(stringResource(body))
    Gap()
}
