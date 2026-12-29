package app.wamove.probe

import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.wamove.core.Check
import app.wamove.core.CheckResult
import app.wamove.core.FileTree
import app.wamove.core.Outcome
import app.wamove.core.ReadProbe
import app.wamove.core.StorageTree
import app.wamove.core.Verdict
import app.wamove.core.WhatsAppApp
import app.wamove.storage.SafTree
import app.wamove.core.WriteProbe
import app.wamove.core.verdict
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Direction { READ, WRITE }

enum class Method { DIRECT, PICKER }

/** A check that was run, by which way, with what came out. */
data class Finished(val direction: Direction, val method: Method, val results: List<CheckResult>, val at: LocalDateTime)

data class ProbeState(
    val access: Boolean = false,
    val method: Method = Method.DIRECT,
    val running: Direction? = null,
    val filesSoFar: Int = 0,
    val finished: List<Finished> = emptyList(),
    val pickerNote: Int? = null,
    val accessNote: Int? = null,
) {
    val canCheck get() = running == null && (access || method == Method.PICKER)

    /** The latest answer for one app and one direction. */
    fun verdict(app: WhatsAppApp, direction: Direction): Verdict =
        verdict(finished.lastOrNull { it.direction == direction }?.results.orEmpty().filter { it.app == app })

    /** What the person should do after the last check. */
    val nextStep: Int?
        get() {
            val last = finished.lastOrNull() ?: return null
            val failed = last.results.filter { it.outcome == Outcome.FAIL }.map { it.check }
            return when {
                Check.CLEAN_UP in failed -> R.string.next_left_behind
                Check.FREE_SPACE in failed -> R.string.next_no_space
                failed.isNotEmpty() && last.method == Method.DIRECT -> R.string.next_try_picker
                failed.isNotEmpty() -> R.string.next_both_refused
                last.direction == Direction.READ && last.results.none { it.check == Check.BACKUP_READ } -> R.string.next_no_backup
                else -> R.string.next_done
            }
        }
}

class ProbeViewModel(app: Application) : AndroidViewModel(app) {
    var state by mutableStateOf(ProbeState())
        private set

    private var picked: SafTree? = null

    fun refreshAccess() {
        val access = hasFileAccess()
        state = state.copy(access = access, accessNote = state.accessNote.takeUnless { access })
    }

    private fun hasFileAccess() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        OLD_PERMISSIONS.all { getApplication<Application>().checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    fun settingsMissing() {
        state = state.copy(accessNote = R.string.access_no_settings)
    }

    fun pickerMissing() {
        state = state.copy(pickerNote = R.string.picker_missing)
    }

    fun picked(uri: Uri?) {
        if (uri == null) return
        val tree = SafTree(getApplication<Application>().contentResolver, uri)
        if (WhatsAppApp.entries.none { tree.reaches(it.folders.first()) }) {
            state = state.copy(pickerNote = R.string.picker_wrong)
            return
        }
        picked = tree
        state = state.copy(method = Method.PICKER, pickerNote = null)
    }

    fun useDirect() {
        state = state.copy(method = Method.DIRECT, pickerNote = null)
    }

    @Suppress("DEPRECATION") // The storage root. Its replacement only hands out folders of this app.
    private fun tree(): StorageTree = when (state.method) {
        Method.DIRECT -> FileTree(Environment.getExternalStorageDirectory())
        Method.PICKER -> checkNotNull(picked)
    }

    fun check(direction: Direction) {
        if (!state.canCheck) return
        val tree = tree()
        val method = state.method
        state = state.copy(running = direction, filesSoFar = 0)
        viewModelScope.launch {
            val results = withContext(Dispatchers.IO) {
                WhatsAppApp.entries.flatMap { app ->
                    when (direction) {
                        Direction.READ -> ReadProbe(tree, onProgress = ::showProgress).run(app)
                        Direction.WRITE -> WriteProbe(tree).run(app)
                    }
                }
            }
            state = state.copy(running = null, finished = state.finished + Finished(direction, method, results, LocalDateTime.now()))
        }
    }

    private fun showProgress(files: Int) {
        viewModelScope.launch { if (state.running != null) state = state.copy(filesSoFar = files) }
    }

    fun report(): String = report(phone(), state)

    private fun phone(): List<String> {
        val packages = getApplication<Application>().packageManager
        val apps = WhatsAppApp.entries.map { app ->
            val version = try {
                packages.getPackageInfo(app.packageName, 0).versionName ?: "unknown version"
            } catch (_: PackageManager.NameNotFoundException) {
                "not installed"
            }
            "${app.label}: $version"
        }
        return listOf(
            "WaMove Test ${BuildConfig.VERSION_NAME}",
            "Phone: ${Build.MANUFACTURER} ${Build.MODEL}",
            "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), security patch ${Build.VERSION.SECURITY_PATCH}",
        ) + apps + "File access: ${if (state.access) "on" else "off"}"
    }

    companion object {
        val OLD_PERMISSIONS = arrayOf(
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
    }
}

private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** Always in English, so that every report reads the same. */
internal fun report(phone: List<String>, state: ProbeState): String = buildString {
    phone.forEach(::appendLine)
    for (run in state.finished) {
        val way = if (run.method == Method.DIRECT) "direct access" else "folder picker"
        appendLine()
        appendLine("${if (run.direction == Direction.READ) "Reading" else "Writing"}, $way, ${TIME.format(run.at)}")
        for (result in run.results) {
            appendLine("${result.outcome} ${result.app.label}, ${result.check.label}: ${result.detail}")
        }
    }
}.trimEnd()
