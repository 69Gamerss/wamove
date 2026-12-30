# WaMove

Moves WhatsApp data, photos and videos straight from one Android phone to another.
No PC, cloud, server, account, ads or analytics. English and Hebrew.

**WaMove is not affiliated with, endorsed by or connected to WhatsApp or Meta.**

## Tested on real phones?

**Not yet.** Everything below was tested only by automated tests on a PC.

| | PC tests | Real phone |
|---|---|---|
| Pairing, encryption, resume, SHA-256, name clashes | yes, two instances on one PC, with dropped connections | no |
| Old and new phone sides of the app, full run | yes, simulated Android 16 | no |
| Screens in English and Hebrew, dark, large text | yes, as pictures | no |
| Reading and writing `Android/media/com.whatsapp` | no, only ordinary folders | no |
| Folder picker | against a simulated provider | no |
| Camera scan, Wi-Fi, hotspot, long transfers in the background | no | no |
| WhatsApp accepting the copied backup | cannot be tested on a PC | **no** |
| Installing an update from the app | download and checks only | no |

Until the last WhatsApp step is confirmed, keep the old phone as it is and do not erase it.

## Use it

You need Android 8 or newer on both phones, and the same phone number for WhatsApp.

1. **Install WaMove on both phones** from the APK. On Samsung phones turn off Auto Blocker first.
2. **Old phone:** in WhatsApp open Settings, Chats, Chat backup, and make a fresh backup.
   With an end-to-end encrypted backup, have its password, passkey or 64-digit key ready.
3. **New phone:** install WhatsApp, but do not open it.
4. **Old phone:** in WaMove tap *This is the old phone*, choose what to move, show the code.
5. **New phone:** tap *This is the new phone*, scan the code, check the list, start.
6. When it is done, open WhatsApp on the new phone, enter the same number, allow access to files, tap **Restore**.

No shared Wi-Fi, or a guest network that keeps phones apart? Tap *Open a hotspot* on the old phone.

**WhatsApp is already in use on the new phone?** WaMove stops and shows both backup dates. Restoring replaces
the chats there. If you choose the old phone's chats, WaMove first moves the existing files to
`WaMove/Saved WhatsApp`. Then WhatsApp has to be uninstalled and installed again *before* copying,
because Android deletes WhatsApp's folder together with the app.

## Limits

- WaMove copies WhatsApp's own backup. WhatsApp itself restores it. Messages newer than the backup do not move.
- Chats of two phones cannot be merged inside WhatsApp. The combined archive is a separate, read-only view.
- WaMove does not decrypt or change WhatsApp's databases, and needs no root.
- Android to Android only. App settings, stickers outside the folder and other apps' data do not move.
- WhatsApp can change its backup at any time, and then a restore may stop working.
- WhatsApp has its own chat transfer (Settings, Chats, Transfer chats). For chats alone, try that first.

## Combined chat archive

In WhatsApp use *Export chat*, *Without media*, on both phones and give the files to WaMove. It joins chats with the
same name, drops likely duplicates and makes them searchable. Two equal messages from the same person at the same
time can look like a duplicate. The archive stays inside the app and is deleted with it.

## Privacy

- Files go from phone to phone over TLS. The QR code holds a one-time token and the fingerprint of the
  certificate, so other devices are refused. Do not let others photograph the code.
- The old phone only reads. It has no command for writing or deleting.
- WaMove uses the internet for one thing: asking GitHub for a newer version, at most once a day,
  and downloading it when you say so. GitHub then sees your IP address, like any website.

| Permission | Why |
|---|---|
| All files access | WhatsApp's folder and the folders you choose |
| Camera | Scan the code. No photos are taken |
| Notifications (optional) | Progress while you use other apps |
| Photo locations (optional) | So photos keep the place where they were taken |
| Nearby devices, or Location on Android 12 and older | Open or join the hotspot |
| Local network (Android 17) | Reach the other phone |
| Install apps | Open Android's installer for an update. You confirm each one |

## Build

JDK 21 and the Android SDK.

```
./gradlew test lintRelease
./gradlew :app:assembleRelease
```

- `core`: plain Kotlin. Protocol, resume, hashing, chat exports.
- `storage`: access through Android's folder picker.
- `app`: screens, service, network, updates.
- `probe`: small test app that only checks access to WhatsApp's folder.

Check a download: `sha256sum WaMove-X.apk` must match the `.sha256` file of the release.
Signing and releases: [docs/SIGNING.md](docs/SIGNING.md).
