package app.wamove

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment

enum class Role { OLD, NEW }

/** What Android lets the app do. [asked] is true once the user answered the question about [missing]. */
data class Access(val files: Boolean = false, val missing: List<String> = emptyList(), val asked: Boolean = false) {
    val networkMissing get() = NETWORK in missing

    /** The optional ones may stay missing, but the user should have seen the question. */
    val ready get() = files && !networkMissing && (missing.isEmpty() || asked)

    companion object {
        val OLD_STORAGE = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        const val NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        fun wanted(role: Role): List<String> = buildList {
            if (Build.VERSION.SDK_INT >= 37) add(NETWORK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            if (role == Role.OLD && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }

        fun has(context: Context, permission: String) =
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

        fun files(context: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            OLD_STORAGE.all { has(context, it) }
        }

        fun hotspotPermission(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
    }
}
