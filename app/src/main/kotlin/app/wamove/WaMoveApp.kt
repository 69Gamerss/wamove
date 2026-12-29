package app.wamove

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.edit
import app.wamove.core.ChatLibrary
import app.wamove.core.Device
import app.wamove.core.FileTree
import app.wamove.core.RoutedTree
import java.io.File
import java.security.SecureRandom

/** Holds what has to outlive the screen: the running transfer and the storage it works on. */
class WaMoveApp : Application() {
    @Suppress("DEPRECATION") // The paths WhatsApp uses are relative to exactly this folder.
    val storage by lazy { RoutedTree(FileTree(Environment.getExternalStorageDirectory())) }
    val sending by lazy { Sending(this, storage, thisDevice(this)) }
    val receiving by lazy { Receiving(this, storage) }
    val chats by lazy { ChatLibrary(File(filesDir, "chats")) }
}

fun thisDevice(context: Context): Device {
    val settings = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    val id = settings.getString("id", null) ?: ByteArray(16).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }.also { settings.edit { putString("id", it) } }
    val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    return Device(id, name?.takeIf(String::isNotBlank) ?: Build.MODEL.orEmpty().ifBlank { "Android" })
}
