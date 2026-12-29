package app.wamove

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.wamove.core.Backup
import app.wamove.core.CancelledException
import app.wamove.core.ConnectionLostException
import app.wamove.core.Hotspot
import app.wamove.core.Journal
import app.wamove.core.Kind
import app.wamove.core.Manifest
import app.wamove.core.NotEnoughSpaceException
import app.wamove.core.NotPairedException
import app.wamove.core.Pairing
import app.wamove.core.PairingCode
import app.wamove.core.Progress
import app.wamove.core.Receiver
import app.wamove.core.RemoteFile
import app.wamove.core.RoutedTree
import app.wamove.core.SenderLink
import app.wamove.core.SharedRoot
import app.wamove.core.StorageTree
import app.wamove.core.Summary
import app.wamove.core.WhatsAppApp
import app.wamove.core.createFolders
import app.wamove.core.findWhatsApp
import app.wamove.core.hasOtherWhatsAppData
import app.wamove.core.setAside
import java.io.File
import java.io.IOException
import java.net.Socket
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

/** Something the old phone offers. */
data class OfferItem(val root: SharedRoot, val app: WhatsAppApp?, val files: Int, val bytes: Long, val backup: Backup?)

/** This phone has WhatsApp data of its own. [here] is its newest backup, if it has one. */
data class Conflict(val app: WhatsAppApp, val here: Backup?, val coming: Backup?)

enum class Choice { KEEP, REPLACE }

data class Offer(val device: String, val items: List<OfferItem>, val conflicts: List<Conflict>, val free: Long?, val closedFolders: Int) {
    val bytes get() = items.sumOf { it.bytes }
}

sealed interface ReceiveState {
    data class Scanning(@param:StringRes val problem: Int? = null) : ReceiveState

    /** [byHand] when Android cannot join by itself and the user has to do it in the Wi-Fi settings. */
    data class Joining(val hotspot: Hotspot, val byHand: Boolean) : ReceiveState
    data class Connecting(val files: Int = 0) : ReceiveState
    data class Review(val offer: Offer, val choices: Map<WhatsAppApp, Choice> = emptyMap(), val needsPicker: Boolean = false) : ReceiveState {
        val decided get() = offer.conflicts.all { it.app in choices }
    }

    /**
     * This phone's own files are saved. WhatsApp has to be installed afresh now, before copying: Android deletes
     * Android/media/com.whatsapp together with the app, so doing it afterwards would delete the copied backup.
     */
    data class Reinstall(val waiting: List<WhatsAppApp>, val saved: String) : ReceiveState
    data class Copying(val progress: Progress?, val stopping: Boolean = false) : ReceiveState
    data class Finished(val summary: Summary, val apps: List<WhatsAppApp>, val saved: String?) : ReceiveState

    /** [needed] and [free] only when space is the problem. [canContinue] when the same pairing is still good. */
    data class Failed(@param:StringRes val message: Int, val canContinue: Boolean, val needed: Long = 0, val free: Long = 0) : ReceiveState
}

/** The new phone's side. */
class Receiving(
    private val context: Context,
    private val tree: StorageTree,
    private val patienceMillis: Long = 5 * 60_000,
    private val newSocket: (() -> Socket)? = null,
    /** When the app was installed, or null when it is not. */
    private val installedAt: (WhatsAppApp) -> Long? = { installTime(context, it) },
) {
    var state: ReceiveState by mutableStateOf(ReceiveState.Scanning())
        private set

    private val wifi by lazy { WifiPath(context) }
    private var code: PairingCode? = null
    private var pairing: Pairing? = null
    private var manifest: Manifest? = null
    private var review: ReceiveState.Review? = null

    // Set once this phone's own files are out of the way.
    private var savedAt = 0L
    private var savedApps = emptySet<WhatsAppApp>()
    private var savedIn: String? = null

    @Volatile
    private var receiver: Receiver? = null

    /** Counts attempts, so that a thread of an abandoned one can no longer change the screen. */
    @Volatile
    private var attempt = 0

    fun scanned(text: String) {
        if (state !is ReceiveState.Scanning) return
        val read = PairingCode.parse(text)
        if (read == null) {
            state = ReceiveState.Scanning(R.string.scan_wrong_code)
            return
        }
        code = read
        val hotspot = read.hotspot
        when {
            hotspot == null -> connect()
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> state = ReceiveState.Joining(hotspot, byHand = true)
            else -> {
                state = ReceiveState.Joining(hotspot, byHand = false)
                val mine = ++attempt
                wifi.join(hotspot) { joined ->
                    if (mine == attempt) if (joined) connect() else state = ReceiveState.Joining(hotspot, byHand = true)
                }
            }
        }
    }

    /** Also the way on after the user joined the hotspot by hand. */
    fun connect() {
        val pairing = Pairing(code ?: return, thisDevice(context).name, newSocket ?: wifi::newSocket)
        this.pairing = pairing
        state = ReceiveState.Connecting()
        val mine = ++attempt
        thread(name = "wamove-connect") {
            val next = try {
                val found = pairing.connect().use { link: SenderLink ->
                    link.manifest { count -> if (count % 200 == 0 && mine == attempt) state = ReceiveState.Connecting(count) }
                }
                manifest = found
                ReceiveState.Review(offer(found)).also { review = it }
            } catch (e: NotPairedException) {
                Log.w(TAG, "Refused", e)
                ReceiveState.Failed(R.string.fail_not_paired, canContinue = false)
            } catch (e: IOException) {
                Log.w(TAG, "No connection", e)
                ReceiveState.Failed(R.string.fail_no_connection, canContinue = false)
            }
            if (mine == attempt) state = next
        }
    }

    private fun journal(manifest: Manifest) =
        Journal(File(context.filesDir, "journals").apply { mkdirs() }.resolve(manifest.device.id))

    private fun offer(manifest: Manifest): Offer {
        val byRoot = manifest.files.groupBy { it.root }
        val items = manifest.roots.mapIndexed { index, root ->
            val files = byRoot[index].orEmpty()
            val app = if (root.kind == Kind.WHATSAPP) appOf(root) else null
            OfferItem(root, app, files.size, files.sumOf { it.size }, if (app == null) null else newestBackup(files))
        }
        val conflicts = journal(manifest).use { journal ->
            items.mapNotNull { it.app }.distinct().filter { tree.hasOtherWhatsAppData(it, journal) }
        }.map { app -> Conflict(app, tree.findWhatsApp(app)?.newest, items.first { it.app == app }.backup) }
        return Offer(manifest.device.name, items, conflicts, tree.freeBytes(), manifest.closedFolders)
    }

    fun choose(app: WhatsAppApp, choice: Choice) = changeReview { it.copy(choices = it.choices + (app to choice)) }

    /** The user picked Android/media in Android's folder picker. */
    fun picked() = changeReview { it.copy(needsPicker = false) }

    private fun changeReview(change: (ReceiveState.Review) -> ReceiveState.Review) {
        (state as? ReceiveState.Review)?.let { old -> change(old).let { review = it; state = it } }
    }

    /** Apps that are still the installation from before their files were saved, or not installed again yet. */
    private fun notReinstalled() = savedApps.filter { (installedAt(it) ?: 0) < savedAt }

    /** After coming back from the settings or the store. */
    fun refresh() {
        (state as? ReceiveState.Reinstall)?.let { state = it.copy(waiting = notReinstalled()) }
    }

    fun start() {
        val review = review ?: return
        val pairing = pairing ?: return
        val all = manifest ?: return
        if (!review.decided) return
        val kept = review.choices.filterValues { it == Choice.KEEP }.keys
        val manifest = all.copy(files = all.files.filter { file -> appOf(all.roots[file.root]) !in kept })
        val apps = manifest.files.mapNotNull { appOf(manifest.roots[it.root]) }.distinct()
        if (state is ReceiveState.Reinstall && notReinstalled().isNotEmpty()) return
        val replace = review.choices.filterValues { it == Choice.REPLACE }.keys
        state = ReceiveState.Copying(null)
        TransferService.start(context, context.getString(R.string.copy_title))
        val mine = ++attempt
        thread(name = "wamove-receive") {
            val next = copy(pairing, manifest, apps, replace, review, mine)
            receiver = null
            if (mine == attempt) {
                state = next
                TransferService.stop()
            }
        }
    }

    private fun copy(
        pairing: Pairing, manifest: Manifest, apps: List<WhatsAppApp>, replace: Set<WhatsAppApp>, review: ReceiveState.Review, mine: Int,
    ): ReceiveState = try {
        journal(manifest).use { journal ->
            val receiver = Receiver(tree, pairing, manifest, journal, patienceMillis) { progress ->
                (state as? ReceiveState.Copying)?.let { if (mine == attempt) state = it.copy(progress = progress) }
                val percent = if (progress.bytesTotal == 0L) 0 else (progress.bytesDone * 100 / progress.bytesTotal).toInt()
                TransferService.show(context.getString(if (progress.reconnecting) R.string.reconnecting else R.string.copy_title), percent)
            }
            this.receiver = receiver
            receiver.checkSpace()
            // Checked again here: the first answer may be from before a pause.
            val aside = replace.filter { it in apps && tree.hasOtherWhatsAppData(it, journal) }
            if (!canCreate(apps)) {
                return@use review.copy(needsPicker = true)
            }
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss", Locale.ROOT))
            for (app in aside) savedIn = tree.setAside(app, stamp)
            if (aside.isNotEmpty()) {
                savedAt = System.currentTimeMillis()
                savedApps = savedApps + aside
            }
            if (notReinstalled().isNotEmpty()) return@use ReceiveState.Reinstall(notReinstalled(), savedIn.orEmpty())
            val summary = receiver.run()
            showInGallery(summary)
            ReceiveState.Finished(summary, apps, savedIn)
        }
    } catch (e: CancelledException) {
        Log.i(TAG, "Stopped", e)
        ReceiveState.Failed(R.string.fail_stopped, canContinue = true)
    } catch (e: NotEnoughSpaceException) {
        ReceiveState.Failed(R.string.fail_space, canContinue = true, needed = e.needed, free = e.free)
    } catch (e: ConnectionLostException) {
        Log.w(TAG, "Lost", e)
        ReceiveState.Failed(R.string.fail_lost, canContinue = true)
    } catch (e: NotPairedException) {
        Log.w(TAG, "Refused", e)
        ReceiveState.Failed(R.string.fail_not_paired, canContinue = false)
    } catch (e: IOException) {
        Log.w(TAG, "Storage", e)
        ReceiveState.Failed(R.string.fail_storage, canContinue = true)
    }

    /** WhatsApp's folder is the one place where Android may say no. Better to know before anything is moved. */
    private fun canCreate(apps: List<WhatsAppApp>): Boolean {
        if ((tree as? RoutedTree)?.picked != null) return true
        return try {
            for (app in apps) {
                val folder = app.folders.first()
                tree.createFolders(folder)
                val test = "$folder/wamove-probe-${System.nanoTime()}"
                tree.createFile(test).close()
                tree.deleteFile(test)
            }
            true
        } catch (e: IOException) {
            Log.w(TAG, "No way into WhatsApp's folder", e)
            false
        }
    }

    private fun showInGallery(summary: Summary) {
        @Suppress("DEPRECATION")
        val storage = Environment.getExternalStorageDirectory()
        summary.written.filterNot { it.startsWith("${RoutedTree.MEDIA}/") }.chunked(500).forEach { part ->
            MediaScannerConnection.scanFile(context, part.map { File(storage, it).path }.toTypedArray(), null, null)
        }
    }

    /** What is copied stays. */
    fun stop() {
        val copying = state as? ReceiveState.Copying ?: return
        state = copying.copy(stopping = true)
        receiver?.cancel()
    }

    fun again() {
        if ((state as? ReceiveState.Failed)?.canContinue == true) review?.let { state = it }
    }

    /** Back to the camera. Forgets the pairing. */
    fun reset() {
        attempt++
        receiver?.cancel()
        wifi.leave()
        code = null
        pairing = null
        manifest = null
        review = null
        savedApps = emptySet()
        savedIn = null
        state = ReceiveState.Scanning()
        TransferService.stop()
    }

    companion object {
        private const val TAG = "WaMove"

        fun installTime(context: Context, app: WhatsAppApp): Long? = try {
            context.packageManager.getPackageInfo(app.packageName, 0).firstInstallTime
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

        fun appOf(root: SharedRoot): WhatsAppApp? = if (root.kind != Kind.WHATSAPP) null else {
            WhatsAppApp.entries.firstOrNull { root.target == it.folders.first() || root.target.startsWith("${it.folders.first()}/") }
        }

        private fun newestBackup(files: List<RemoteFile>): Backup? = files
            .filter { it.path.substringAfterLast('/').startsWith("msgstore") && "Databases" in it.path.split('/') }
            .maxByOrNull { it.modified }?.let { Backup(it.path.substringAfterLast('/'), it.size, it.modified) }
    }
}
