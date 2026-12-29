package app.wamove.probe

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import app.wamove.storage.SafTree

class MainActivity : ComponentActivity() {
    private val viewModel: ProbeViewModel by viewModels()

    private val folderPicker = registerForActivityResult(OpenDocumentTree()) { viewModel.picked(it) }
    private val oldPermissions = registerForActivityResult(RequestMultiplePermissions()) { viewModel.refreshAccess() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WaMoveTheme {
                ProbeScreen(
                    state = viewModel.state,
                    report = viewModel::report,
                    onAllowAccess = ::askForAccess,
                    onCheck = viewModel::check,
                    onOpenPicker = ::openPicker,
                    onUseDirect = viewModel::useDirect,
                    onShare = ::share,
                    onCopy = ::copy,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshAccess()
    }

    private fun askForAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) openAccessSettings() else oldPermissions.launch(ProbeViewModel.OLD_PERMISSIONS)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun openAccessSettings() {
        val pages = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", packageName, null)),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), // Some phones only have the list of all apps.
        )
        if (pages.none(::tryToOpen)) viewModel.settingsMissing()
    }

    private fun tryToOpen(intent: Intent) = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    private fun openPicker() = try {
        folderPicker.launch(SafTree.START)
    } catch (_: ActivityNotFoundException) {
        viewModel.pickerMissing()
    }

    private fun share(report: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
        startActivity(Intent.createChooser(send, null))
    }

    private fun copy(report: String) =
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.report), report))
}
