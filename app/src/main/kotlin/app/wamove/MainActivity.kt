package app.wamove

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import app.wamove.core.WhatsAppApp
import app.wamove.storage.SafTree

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val app get() = application as WaMoveApp

    private val permissions = registerForActivityResult(RequestMultiplePermissions()) { model.answered() }
    private val oldStorage = registerForActivityResult(RequestMultiplePermissions()) { model.refresh() }
    private val cameraPermission = registerForActivityResult(RequestPermission()) { model.cameraAnswered(it) }
    private val hotspotPermission = registerForActivityResult(RequestMultiplePermissions()) { given ->
        if (given[Access.hotspotPermission()] == true) app.sending.openHotspot() else app.sending.hotspotNotAllowed()
    }
    private val mediaPicker = registerForActivityResult(OpenDocumentTree()) { model.pickedMedia(it) }
    private val folderPicker = registerForActivityResult(OpenDocumentTree()) { model.addFolder(it) }
    private val exportPicker = registerForActivityResult(OpenMultipleDocuments()) { model.addExports(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) takeExports(intent)
        setContent { WaMoveTheme { Content() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeExports(intent)
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
    }

    /** Chats that arrive through WhatsApp's "Export chat". */
    private fun takeExports(intent: Intent) {
        val files = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        // Only what other apps share. A file:// address could point into this app's own data.
        model.askToAdd(files.filter { it.scheme == "content" && it.authority != "$packageName.files" })
    }

    @Composable
    private fun Content() {
        var askToStop by rememberSaveable { mutableStateOf(false) }
        val busy = app.sending.state is SendState.Connected && model.screen == Screen.OLD ||
            app.receiving.state is ReceiveState.Copying && model.screen == Screen.NEW
        val back: () -> Unit = { if (busy) askToStop = true else model.back() }
        BackHandler(enabled = model.screen != Screen.HOME, onBack = back)

        when (model.screen) {
            Screen.HOME -> HomeScreen(model.update, model::open)
            Screen.OLD -> if (model.access.ready || app.sending.state != SendState.Idle) OldPhone(back) else AccessContent(Role.OLD)
            Screen.NEW -> if (model.access.ready || app.receiving.state !is ReceiveState.Scanning) NewPhone(back) else AccessContent(Role.NEW)
            Screen.ARCHIVE -> ArchiveScreen(model.archive, { openPicker { exportPicker.launch(EXPORT_TYPES) } }, model::open, model::search, back)
            Screen.CHAT -> model.archive.chats.firstOrNull { it.name == model.openChat }?.let {
                ChatScreen(it, model.archive, model::search, model::rename, model::deleteChat, back)
            }
            Screen.ABOUT -> AboutScreen(model.installed, model.update, model.downloaded, model::checkForUpdate, model::downloadUpdate, ::install, back)
        }

        model.shared?.let { SharedDialog(it, model::answerShared) }

        if (askToStop && busy) {
            Ask(
                stringResource(R.string.stop_title), stringResource(R.string.stop_body), stringResource(R.string.stop), stringResource(R.string.keep_going),
                onYes = {
                    askToStop = false
                    if (model.screen == Screen.NEW) app.receiving.stop() else model.back()
                },
                onNo = { askToStop = false },
            )
        }
    }

    @Composable
    private fun AccessContent(role: Role) = AccessScreen(
        role, model.access, model.accessProblem, ::askForFiles,
        onAllowRest = { permissions.launch(model.access.missing.toTypedArray()) }, onSettings = ::openAppSettings, onBack = model::back,
    )

    @Composable
    private fun OldPhone(back: () -> Unit) = when (val state = app.sending.state) {
        SendState.Idle -> ChooseScreen(
            model.choices, System.currentTimeMillis(), model.pickerNote, model::toggle, ::openWhatsApp, ::pickMedia,
            { openPicker { folderPicker.launch(null) } }, model::startSending, back,
        )
        is SendState.Waiting -> CodeScreen(state, app.sending::refresh, ::openHotspot, back)
        is SendState.Connected -> SendingScreen(state, back)
        is SendState.Finished -> SentScreen(state, back)
    }

    @Composable
    private fun NewPhone(back: () -> Unit) {
        val receiving = app.receiving
        when (val state = receiving.state) {
            is ReceiveState.Scanning -> ScanScreen(
                state.problem, model.camera, model.cameraRefused, { cameraPermission.launch(Manifest.permission.CAMERA) }, ::openAppSettings, back,
            ) { Viewfinder(receiving::scanned) }
            is ReceiveState.Joining -> JoinScreen(state, { tryToOpen(Intent(Settings.ACTION_WIFI_SETTINGS)) }, receiving::connect, back)
            is ReceiveState.Connecting -> ConnectingScreen(state, back)
            is ReceiveState.Review -> ReviewScreen(
                state, ::isInstalled, model.pickerNote, receiving::choose, ::installWhatsApp, ::pickMedia, receiving::start, back,
            )
            is ReceiveState.Reinstall -> ReinstallScreen(state, ::openAppInfo, ::installWhatsApp, receiving::start, back)
            is ReceiveState.Copying -> CopyingScreen(state, back)
            is ReceiveState.Finished -> FinishedScreen(state, ::openWhatsApp, back)
            is ReceiveState.Failed -> FailedScreen(state, receiving::again, receiving::reset, back)
        }
    }

    private fun askForFiles() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) openFileAccess() else oldStorage.launch(Access.OLD_STORAGE)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun openFileAccess() {
        val pages = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:$packageName".toUri()),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), // Some phones only have the list of all apps.
        )
        if (pages.none(::tryToOpen)) model.settingsMissing()
    }

    private fun openAppSettings() {
        tryToOpen(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
    }

    private fun openAppInfo(whatsApp: WhatsAppApp) {
        // Once it is uninstalled there is no such page, and the store is the next step.
        val page = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${whatsApp.packageName}".toUri())
        if (!isInstalled(whatsApp) || !tryToOpen(page)) installWhatsApp(whatsApp)
    }

    private fun tryToOpen(intent: Intent) = try {
        startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        Log.w("WaMove", "Nothing opens this", e)
        false
    }

    private fun openHotspot() {
        val permission = Access.hotspotPermission()
        // Android only offers the exact location together with the rough one.
        val both = if (permission == Manifest.permission.ACCESS_FINE_LOCATION) arrayOf(permission, Manifest.permission.ACCESS_COARSE_LOCATION) else arrayOf(permission)
        if (Access.has(this, permission)) app.sending.openHotspot() else hotspotPermission.launch(both)
    }

    private fun pickMedia() = openPicker { mediaPicker.launch(SafTree.START) }

    private fun openPicker(launch: () -> Unit) = try {
        launch()
    } catch (e: ActivityNotFoundException) {
        Log.w("WaMove", "No picker", e)
        model.pickerProblem(R.string.picker_missing)
    }

    private fun isInstalled(whatsApp: WhatsAppApp) = packageManager.getLaunchIntentForPackage(whatsApp.packageName) != null

    private fun openWhatsApp(whatsApp: WhatsAppApp) {
        packageManager.getLaunchIntentForPackage(whatsApp.packageName)?.let(::tryToOpen) ?: installWhatsApp(whatsApp)
    }

    private fun installWhatsApp(whatsApp: WhatsAppApp) {
        val store = Intent(Intent.ACTION_VIEW, "market://details?id=${whatsApp.packageName}".toUri())
        if (!tryToOpen(store)) tryToOpen(Intent(Intent.ACTION_VIEW, "https://www.whatsapp.com/android".toUri()))
    }

    /** Opens Android's own installer, which asks the user. */
    @SuppressLint("RequestInstallPackagesPolicy") // Not in the Play Store. Updates come from GitHub.
    private fun install(update: UpdateState.Downloaded) {
        val file = FileProvider.getUriForFile(this, "$packageName.files", update.file)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val opened = try {
            tryToOpen(intent)
        } catch (e: SecurityException) {
            Log.w("WaMove", "Installer refused", e)
            false
        }
        if (!opened) model.installerRefused()
    }

    private companion object {
        // Some file apps know .txt or .zip only by a general type.
        val EXPORT_TYPES = arrayOf("text/plain", "application/zip", "application/x-zip-compressed", "application/octet-stream")
    }
}
