# WaMove plan

WaMove copies WhatsApp data, photos and videos straight from one Android phone to another.
It is not affiliated with WhatsApp.

## State

All parts are written and pass their tests on a PC. Nothing has run on a real phone yet.

0. **Storage probe.** Built. Waiting for reports from real phones.
1. **Transfer engine.** Done, tested with two local instances and dropped connections.
2. **WhatsApp flow.** Done. Open: a real restore on a spare phone.
3. **Photos and videos.** Done. Open: dates, gallery scan and photo locations on a real phone.
4. **GitHub.** Workflows, wrapper and signing guide are ready. Repo created only after a yes.
5. **Combined chat archive.** Done, tested with made-up exports. Open: exports from real phones.

## Shape

- `core`: plain Kotlin, no Android. Protocol, hashing, name clashes, export parsing. Runs in fast unit tests.
- `storage`: access through the folder picker.
- `app`: Compose screens, foreground service, storage and network access.
- `probe`: the test app from step 0. Removed once real phones have reported.

## Risks, and what settles each one

| Risk | Settled by |
|---|---|
| Android refuses access to `Android/media/com.whatsapp`, or refuses to create it | The probe, on real phones. Fallback: system folder picker |
| Uninstalling WhatsApp deletes `Android/media/com.whatsapp` (confirmed in Android's source) | The app has WhatsApp reinstalled before copying, and checks the install time |
| WhatsApp ignores a backup that another app copied in | Only a real restore on a spare phone, in step 2 |
| Apps built for Android 17 (SDK 37) need a permission to reach the local network | Ask for `ACCESS_LOCAL_NETWORK`, explained first |
| Android may hide photo locations from apps without `ACCESS_MEDIA_LOCATION`, which would change the copied file | Ask for it, then compare hashes of a real photo in step 3 |
| Guest Wi-Fi blocks phones from seeing each other | Local hotspot fallback |
| Android stops long background work | Foreground service, tested with a transfer of several hours |
| Samsung Auto Blocker refuses apps from outside a store | Clear message, setup note in the README |

## Rules that do not change

- The old phone is read only. No delete, no rename, no write.
- WhatsApp databases are never decrypted, changed or merged.
- Existing data on the new phone is never replaced without a saved copy and a clear choice.
