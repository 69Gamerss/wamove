package app.wamove

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UpdaterTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val github = FakeGitHub()
    private val updater = Updater(app, github.releases)
    private val apk = ByteArray(300_000) { (it * 31).toByte() }
    private val target = File(app.cacheDir, "update/WaMove-1.2.apk")

    @Before fun installed() = installOwn(app)

    @After fun stop() = github.close()

    @Test fun `the newest release is read from the redirect`() {
        github.latestIs("/releases/tag/v1.2")
        assertEquals("1.2", updater.latestVersion())
    }

    @Test fun `the request does not name the phone`() {
        github.latestIs("/releases/tag/v1.2")
        updater.latestVersion()
        val agent = github.requests.single().lines().single { it.startsWith("User-Agent:", ignoreCase = true) }
        assertEquals("User-Agent: WaMove", agent)
    }

    @Test fun `anything but a plain version number is refused`() {
        for (page in listOf("/releases", "/releases/tag/beta", "/releases/tag/v1.2/../../other", "/releases/tag/v99999999999.1")) {
            github.latestIs(page)
            assertThrows(page, IOException::class.java) { updater.latestVersion() }
        }
    }

    @Test fun `versions are compared as numbers`() {
        assertTrue(Updater.isNewer("1.10", than = "1.9"))
        assertTrue(Updater.isNewer("2.0", than = "1.9"))
        assertTrue(Updater.isNewer("1.2.1", than = "1.2"))
        assertFalse(Updater.isNewer("1.2", than = "1.2"))
        assertFalse(Updater.isNewer("1.2.0", than = "1.2"))
        assertFalse(Updater.isNewer("1.1", than = "1.2"))
    }

    @Test fun `a newer version with the same key is downloaded whole`() {
        github.offer("1.2", apk)
        describe(app, target, code = 3)
        val progress = ArrayList<Float>()
        val file = updater.download("1.2", progress::add)
        assertEquals(target, file)
        assertArrayEquals(apk, file.readBytes())
        assertEquals(1f, progress.last())
        assertEquals(progress.sorted(), progress)
    }

    @Test fun `a file signed with another key is refused and deleted`() =
        refused("Another key") { describe(app, target, code = 3, key = OTHER_KEY) }

    @Test fun `another app is refused and deleted`() =
        refused("Another app: com.example.other") { describe(app, target, code = 3, name = "com.example.other") }

    @Test fun `a version that is not newer is refused and deleted`() = refused("Not newer: 2") { describe(app, target, code = 2) }

    @Test fun `a file without a readable signature is refused and deleted`() =
        refused("No readable signature") { describe(app, target, code = 3, key = null) }

    @Test fun `a file that is no app is refused and deleted`() = refused("Not an app") { }

    @Test fun `a file with another checksum, or none, is refused and deleted`() {
        github.offer("1.2", apk)
        describe(app, target, code = 3)
        github.text("1.2", "WaMove-1.2.apk.sha256", "0".repeat(64))
        assertEquals("Another checksum", assertThrows(UntrustedUpdateException::class.java) { updater.download("1.2") {} }.message)
        assertFalse(target.exists())
    }

    @Test fun `what is new comes from the release and may be missing`() {
        assertEquals(null, updater.whatsNew("1.2"))
        github.text("1.2", "whats-new.txt", "Faster.\nמהיר יותר.\n")
        assertEquals("Faster.\nמהיר יותר.", updater.whatsNew("1.2"))
    }

    @Test fun `a cut-off download fails and leaves no file`() {
        github.offer("1.2", apk.copyOf(1000), announced = apk.size)
        describe(app, target, code = 3)
        assertThrows(IOException::class.java) { updater.download("1.2") {} }
        assertFalse(target.exists())
    }

    @Test fun `an oversized download is refused`() {
        github.offer("1.2", apk, announced = 200_000_000)
        assertThrows(IOException::class.java) { updater.download("1.2") {} }
        assertFalse(target.exists())
    }

    @Test fun `a missing file fails`() {
        assertThrows(IOException::class.java) { updater.download("1.2") {} }
    }

    private fun refused(reason: String, describe: () -> Unit) {
        github.offer("1.2", apk)
        describe()
        val refusal = assertThrows(UntrustedUpdateException::class.java) { updater.download("1.2") {} }
        assertEquals(reason, refusal.message)
        assertFalse(target.exists())
    }

    companion object {
        const val OWN_KEY = "0a0b"
        const val OTHER_KEY = "0c0d"

        private fun signedWith(key: String) = SigningInfo().also { shadowOf(it).setSignatures(arrayOf(Signature(key))) }

        /** WaMove 1.1 is on the phone. */
        fun installOwn(app: Application) {
            shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).apply {
                longVersionCode = 2
                signingInfo = signedWith(OWN_KEY)
            }
        }

        /** Tells the fake package manager what Android would read from the APK at [file]. */
        fun describe(app: Application, file: File, code: Long, name: String = app.packageName, key: String? = OWN_KEY) {
            shadowOf(app.packageManager).setPackageArchiveInfo(file.path, PackageInfo().apply {
                packageName = name
                longVersionCode = code
                signingInfo = key?.let(::signedWith)
            })
        }
    }
}
