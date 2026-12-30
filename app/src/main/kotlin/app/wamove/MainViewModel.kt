package app.wamove

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.wamove.core.ArchiveFullException
import app.wamove.core.Chat
import app.wamove.core.ChatMessage
import app.wamove.core.FolderSize
import app.wamove.core.Kind
import app.wamove.core.RoutedTree
import app.wamove.core.SharedRoot
import app.wamove.core.WhatsAppApp
import app.wamove.core.WhatsAppFolder
import app.wamove.core.canShare
import app.wamove.core.findWhatsApp
import app.wamove.core.sizeOf
import app.wamove.core.withoutNested
import app.wamove.storage.SafTree
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, OLD, NEW, ARCHIVE, CHAT, ABOUT }

/** Everything the old phone can offer. [sizes] fills up while folders are counted. */
data class Choices(
    val loading: Boolean = true,
    val whatsApps: List<WhatsAppFolder> = emptyList(),
    /** WhatsApp is there, but Android does not open its folder. */
    val blocked: Boolean = false,
    val folders: List<String> = emptyList(),
    val sizes: Map<String, FolderSize> = emptyMap(),
    val chosen: Set<String> = emptySet(),
    @param:StringRes val problem: Int? = null,
) {
    val chosenBytes get() = withoutNested(chosen).sumOf { sizes[it]?.bytes ?: 0 }

    fun roots(): List<SharedRoot> = whatsApps.filter { it.path in chosen }.map { it.toRoot() } +
        withoutNested(folders.filter { it in chosen }).map { SharedRoot(Kind.FILES, it, it) }
}

data class Match(val chat: String, val message: ChatMessage)

/** Files another app wants to put into the archive. Nothing is added before the user agrees. */
data class Shared(val files: List<Uri>, val names: List<String>) {
    companion object { const val SHOWN = 5 }
}

data class Archive(
    val loading: Boolean = true,
    val adding: Boolean = false,
    val chats: List<Chat> = emptyList(),
    val added: Int = 0,
    val refused: Int = 0,
    val full: Boolean = false,
    val query: String = "",
    val matches: List<Match>? = null,
) {
    companion object { const val LIMIT = 300 }
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data object CheckFailed : UpdateState
    data class Available(val version: String, val whatsNew: String?) : UpdateState
    data class Downloading(val version: String) : UpdateState
    data class Downloaded(val version: String, val file: File) : UpdateState
    data class Failed(val version: String, @param:StringRes val reason: Int) : UpdateState
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as WaMoveApp
    private val storage: RoutedTree get() = app.storage
    private val settings = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val updater = Updater(app)
    val installed: String = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()

    var screen by mutableStateOf(startScreen())
        private set
    var access by mutableStateOf(Access())
        private set
    @get:StringRes
    var accessProblem: Int? by mutableStateOf(null)
        private set
    var camera by mutableStateOf(false)
        private set
    var cameraRefused by mutableStateOf(false)
        private set
    var choices by mutableStateOf(Choices())
        private set
    var archive by mutableStateOf(Archive())
        private set
    var openChat: String? by mutableStateOf(null)
        private set
    var update: UpdateState by mutableStateOf(UpdateState.Idle)
        private set
    var downloaded by mutableFloatStateOf(0f)
        private set

    private var asked = false
    private var loading: Job? = null
    private var searching: Job? = null

    /** After the app was closed from the list of recent apps, a running transfer is still there. */
    private fun startScreen() = when {
        app.sending.state != SendState.Idle -> Screen.OLD
        app.receiving.state !is ReceiveState.Scanning -> Screen.NEW
        else -> Screen.HOME
    }

    init {
        val known = settings.getString(LATEST, null)
        if (known != null && Updater.isNewer(known, than = installed)) update = UpdateState.Available(known, settings.getString(NOTES, null))
        val lastCheck = settings.getLong(CHECKED, 0)
        if (System.currentTimeMillis() - lastCheck !in 0 until TimeUnit.DAYS.toMillis(1)) look(asked = false)
    }

    // Going around

    fun open(target: Screen) {
        screen = target
        refresh()
        if (target == Screen.ARCHIVE) loadChats()
    }

    fun open(chat: String) {
        openChat = chat
        screen = Screen.CHAT
        search("")
    }

    fun back() {
        when (screen) {
            Screen.CHAT -> { search(""); screen = Screen.ARCHIVE }
            Screen.OLD -> {
                val waiting = app.sending.state is SendState.Waiting
                if (app.sending.state != SendState.Idle) app.sending.stop()
                if (waiting) refresh() else screen = Screen.HOME
            }
            Screen.NEW -> {
                app.receiving.reset()
                screen = Screen.HOME
            }
            else -> screen = Screen.HOME
        }
    }

    // Access

    fun refresh() {
        val role = when (screen) {
            Screen.OLD -> Role.OLD
            Screen.NEW -> Role.NEW
            else -> return
        }
        val before = access
        access = Access(Access.files(app), Access.wanted(role).filterNot { Access.has(app, it) }, asked)
        if (access.files) accessProblem = null
        camera = Access.has(app, android.Manifest.permission.CAMERA)
        if (camera) cameraRefused = false
        app.receiving.refresh()
        // Also after coming back from WhatsApp, where a new backup may have been made.
        if (role == Role.OLD && access.ready && app.sending.state == SendState.Idle) loadChoices(fresh = !before.ready)
    }

    fun answered() {
        asked = true
        refresh()
        if (access.networkMissing) accessProblem = R.string.access_network_refused
    }

    fun settingsMissing() { accessProblem = R.string.access_no_settings }

    fun cameraAnswered(granted: Boolean) {
        camera = granted
        cameraRefused = !granted
    }

    // What to send

    private fun loadChoices(fresh: Boolean) {
        loading?.cancel()
        if (fresh) choices = Choices()
        loading = viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { WhatsAppApp.entries.mapNotNull { storage.findWhatsApp(it) } }
            val blocked = withContext(Dispatchers.IO) {
                WhatsAppApp.entries.any { app -> app.folders.first().let { storage.stat(it) != null && storage.list(it) == null } }
            }
            val usual = withContext(Dispatchers.IO) { USUAL.filter { storage.stat(it)?.isDirectory == true } }
            val first = choices.loading
            val folders = usual + choices.folders.filter { it !in usual }
            choices = choices.copy(
                loading = false,
                whatsApps = found,
                blocked = blocked,
                folders = folders,
                chosen = if (first) (found.map { it.path } + usual.filter { it in PRESELECTED }).toSet() else choices.chosen,
            )
            count(found.map { it.path } + folders)
        }
    }

    private suspend fun count(paths: List<String>) {
        for (path in paths) {
            val size = withContext(Dispatchers.IO) { storage.sizeOf(path) }
            choices = choices.copy(sizes = choices.sizes + (path to size))
        }
    }

    fun toggle(path: String) {
        choices = choices.copy(chosen = if (path in choices.chosen) choices.chosen - path else choices.chosen + path)
    }

    fun addFolder(uri: Uri?) {
        val id = DocumentsContract.getTreeDocumentId(uri ?: return)
        val path = id.substringAfter(':', "").trim('/')
        if (uri.authority != SafTree.STORAGE_AUTHORITY || !id.startsWith("primary:") || !canShare(path) || storage.stat(path)?.isDirectory != true) {
            choices = choices.copy(problem = R.string.folder_not_possible)
            return
        }
        choices = choices.copy(folders = (choices.folders + path).distinct(), chosen = choices.chosen + path, problem = null)
        viewModelScope.launch { count(listOf(path)) }
    }

    fun startSending() = app.sending.start(choices.roots())

    /** Android/media, picked by hand because direct access was refused. */
    fun pickedMedia(uri: Uri?) {
        val tree = SafTree(app.contentResolver, uri ?: return)
        if (!tree.reaches(RoutedTree.MEDIA)) {
            pickerProblem(R.string.picker_wrong)
            return
        }
        storage.picked = tree
        pickerNote = null
        if (screen == Screen.OLD) loadChoices(fresh = true) else app.receiving.picked()
    }

    @get:StringRes
    var pickerNote: Int? by mutableStateOf(null)
        private set

    fun pickerProblem(@StringRes note: Int) { pickerNote = note }

    // Archive

    private fun loadChats() {
        viewModelScope.launch {
            val chats = withContext(Dispatchers.IO) { app.chats.chats() }
            archive = archive.copy(loading = false, adding = false, chats = chats)
        }
    }

    var shared by mutableStateOf<Shared?>(null)
        private set

    fun askToAdd(files: List<Uri>) {
        if (files.isEmpty()) return
        viewModelScope.launch {
            val names = withContext(Dispatchers.IO) { files.take(Shared.SHOWN).map(::shownName) }
            shared = Shared(files, names)
        }
    }

    fun answerShared(add: Boolean) {
        val files = shared?.files.orEmpty()
        shared = null
        if (add) addExports(files)
    }

    private fun shownName(uri: Uri) = try {
        nameOf(uri)
    } catch (e: RuntimeException) { // Whatever the other app throws.
        Log.w("WaMove", "Shared file without a name", e)
        "?"
    }.take(80)

    fun addExports(files: List<Uri>) {
        if (files.isEmpty()) return
        screen = Screen.ARCHIVE
        archive = archive.copy(adding = true, added = 0, refused = 0, full = false)
        viewModelScope.launch {
            var full = false
            val names = withContext(Dispatchers.IO) {
                files.map { file ->
                    try {
                        addExport(file)
                    } catch (_: ArchiveFullException) {
                        full = true
                        null
                    }
                }
            }
            archive = archive.copy(full = full, added = names.filterNotNull().distinct().size, refused = names.count { it == null })
            loadChats()
        }
    }

    private fun addExport(uri: Uri): String? = try {
        app.contentResolver.openInputStream(uri)?.use { app.chats.add(nameOf(uri), it) }
    } catch (e: ArchiveFullException) {
        throw e
    } catch (e: IOException) {
        Log.w("WaMove", "Export not read", e)
        null
    } catch (e: RuntimeException) { // Whatever the other app throws.
        Log.w("WaMove", "Export not opened", e)
        null
    }

    private fun nameOf(uri: Uri): String {
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return (name ?: uri.lastPathSegment ?: "chat.txt").substringAfterLast('/')
    }

    fun rename(to: String) = changeChat { from ->
        app.chats.rename(from, to)
        openChat = to.trim().ifEmpty { from }
    }

    fun deleteChat() {
        screen = Screen.ARCHIVE
        changeChat { app.chats.delete(it) }
    }

    private fun changeChat(change: (String) -> Unit) {
        val chat = openChat ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    change(chat)
                } catch (e: IOException) {
                    Log.w("WaMove", "Archive not changed", e)
                }
            }
            loadChats()
        }
    }

    fun search(query: String) {
        archive = archive.copy(query = query, matches = if (query.isBlank()) null else archive.matches)
        searching?.cancel()
        if (query.isBlank()) return
        val chats = if (screen == Screen.CHAT) archive.chats.filter { it.name == openChat } else archive.chats
        searching = viewModelScope.launch {
            delay(200) // Until the user stops typing.
            val words = query.trim()
            val matches = withContext(Dispatchers.Default) {
                chats.asSequence().flatMap { chat ->
                    chat.messages.asSequence()
                        .filter { it.text.contains(words, ignoreCase = true) || it.sender?.contains(words, ignoreCase = true) == true }
                        .map { Match(chat.name, it) }
                }.take(Archive.LIMIT).toList()
            }
            archive = archive.copy(matches = matches)
        }
    }

    // Updates

    fun checkForUpdate() {
        update = UpdateState.Checking
        look(asked = true)
    }

    private fun look(asked: Boolean) {
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                try {
                    val latest = updater.latestVersion()
                    latest to if (Updater.isNewer(latest, than = installed)) updater.whatsNew(latest) else null
                } catch (e: IOException) {
                    Log.w("WaMove", "No answer about new versions", e)
                    null
                }
            }
            settings.edit {
                // Also after a failure: on its own, the app asks once a day at most.
                putLong(CHECKED, System.currentTimeMillis())
                if (found != null) {
                    putString(LATEST, found.first)
                    putString(NOTES, found.second)
                }
            }
            when {
                found != null && Updater.isNewer(found.first, than = installed) -> update = UpdateState.Available(found.first, found.second)
                asked -> update = if (found == null) UpdateState.CheckFailed else UpdateState.UpToDate
            }
        }
    }

    fun downloadUpdate() {
        val version = when (val current = update) {
            is UpdateState.Available -> current.version
            is UpdateState.Failed -> current.version
            else -> return
        }
        downloaded = 0f
        update = UpdateState.Downloading(version)
        viewModelScope.launch {
            update = withContext(Dispatchers.IO) {
                try {
                    UpdateState.Downloaded(version, updater.download(version) { downloaded = it })
                } catch (e: IOException) {
                    Log.w("WaMove", "Update was not downloaded", e)
                    UpdateState.Failed(version, if (e is UntrustedUpdateException) R.string.update_untrusted else R.string.update_download_failed)
                }
            }
        }
    }

    fun installerRefused() {
        (update as? UpdateState.Downloaded)?.let { update = UpdateState.Failed(it.version, R.string.update_not_opened) }
    }

    private companion object {
        const val CHECKED = "checked"
        const val LATEST = "latest"
        const val NOTES = "notes"
        val USUAL = listOf("DCIM", "Pictures", "Movies", "Documents", "Download")
        val PRESELECTED = setOf("DCIM", "Pictures", "Movies")
    }
}
