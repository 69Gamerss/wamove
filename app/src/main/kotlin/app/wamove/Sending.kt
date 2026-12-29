package app.wamove

import android.content.Context
import android.text.format.Formatter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.wamove.core.Device
import app.wamove.core.Hotspot
import app.wamove.core.LocalAddresses
import app.wamove.core.SendServer
import app.wamove.core.SharedRoot
import app.wamove.core.SpeedMeter
import app.wamove.core.StorageTree
import java.util.concurrent.atomic.AtomicLong

sealed interface SendState {
    data object Idle : SendState

    /** [code] is null while the phone is in no network that another phone could reach. */
    data class Waiting(val code: String?, val hotspot: HotspotState = HotspotState.Off) : SendState
    data class Connected(val device: String, val sent: Long = 0, val bytesPerSecond: Long = 0, val lost: Boolean = false) : SendState
    data class Finished(val sent: Long) : SendState
}

sealed interface HotspotState {
    data object Off : HotspotState
    data object Opening : HotspotState
    data object Refused : HotspotState
    data class Open(val hotspot: Hotspot) : HotspotState
}

/** The old phone's side. It only ever reads. */
class Sending(
    private val context: Context,
    private val tree: StorageTree,
    private val device: Device,
    private val addresses: () -> List<String> = LocalAddresses::find,
) {
    var state: SendState by mutableStateOf(SendState.Idle)
        private set

    private var server: SendServer? = null
    private val host by lazy { HotspotHost(context) }
    private val sent = AtomicLong()
    private val meter = SpeedMeter()
    private var lastShown = 0L

    fun start(roots: List<SharedRoot>) {
        stop()
        sent.set(0)
        meter.reset()
        server = SendServer(tree, roots, device, listener = Listener()).also { it.start() }
        state = SendState.Waiting(null)
        refresh()
        TransferService.start(context, context.getString(R.string.send_waiting))
    }

    /** Looks for networks again, for example after the user turned on Wi-Fi. */
    fun refresh() {
        val waiting = state as? SendState.Waiting ?: return
        val found = addresses()
        val hotspot = (waiting.hotspot as? HotspotState.Open)?.hotspot
        val code = if (found.isEmpty()) null else server?.pairingCode(found, hotspot)?.encode()
        if (code != waiting.code) state = waiting.copy(code = code)
    }

    fun openHotspot() {
        val waiting = state as? SendState.Waiting ?: return
        state = waiting.copy(hotspot = HotspotState.Opening)
        host.open { hotspot ->
            (state as? SendState.Waiting)?.let {
                state = it.copy(code = null, hotspot = if (hotspot == null) HotspotState.Refused else HotspotState.Open(hotspot))
                refresh()
            }
        }
    }

    fun hotspotNotAllowed() {
        (state as? SendState.Waiting)?.let { state = it.copy(hotspot = HotspotState.Refused) }
    }

    fun stop() {
        server?.close()
        server = null
        if (state is SendState.Waiting || state is SendState.Connected) host.close()
        state = SendState.Idle
        TransferService.stop()
    }

    /** Called from the server's own threads. */
    private inner class Listener : SendServer.Listener {
        override fun onPaired(deviceName: String) = update { SendState.Connected(deviceName, sent.get()) }

        override fun onSent(bytes: Int) {
            val total = sent.addAndGet(bytes.toLong())
            synchronized(this@Sending) {
                val now = System.nanoTime()
                if (now - lastShown < 300_000_000) return
                lastShown = now
                val speed = meter.bytesPerSecond(total)
                update { (it as? SendState.Connected)?.copy(sent = total, bytesPerSecond = speed, lost = false) ?: it }
                TransferService.show(context.getString(R.string.send_notification, Formatter.formatShortFileSize(context, total)), null)
            }
        }

        override fun onConnectionLost() = update {
            meter.reset()
            (it as? SendState.Connected)?.copy(bytesPerSecond = 0, lost = true) ?: it
        }

        override fun onFinished() {
            update { SendState.Finished(sent.get()) }
            // The other phone may still wait for its answer, so close a little later and not on this thread.
            Thread {
                Thread.sleep(500)
                if (state is SendState.Finished) {
                    server?.close()
                    host.close()
                    TransferService.stop()
                }
            }.start()
        }

        private fun update(change: (SendState) -> SendState) = synchronized(this@Sending) {
            if (state != SendState.Idle && state !is SendState.Finished) state = change(state)
        }
    }
}
