# WaMove plan

WaMove copies WhatsApp data, photos and videos straight from one Android phone to another.
It is not affiliated with WhatsApp.

## Order of work

0. **Storage probe (now).** A small app that reads and writes `Android/media/com.whatsapp`. Stop until real phones report back.
1. **Transfer engine.** QR pairing, TLS with a pinned certificate, resume, SHA-256 check, rename. Plain Kotlin, tested with two local instances and a dropped connection.
2. **WhatsApp flow.** Backup date check, full folder copy, warnings before replacing, guided restore.
3. **Photos and videos.** Folder choice with sizes, merge, dates, gallery scan.
4. **GitHub.** Tests and lint on push, signed release on a tag, in-app updates. Repo created only after a yes.
5. **Combined chat archive.** Import of exported chats, search, read-only view.

## Shape

- `core`: plain Kotlin, no Android. Protocol, hashing, name clashes, export parsing. Runs in fast unit tests.
- `app`: Compose screens, foreground service, storage and network access.
- `probe`: the test app from step 0. Removed once `app` replaces it.

## Risks, and what settles each one

| Risk | Settled by |
|---|---|
| Android refuses access to `Android/media/com.whatsapp`, or refuses to create it | The probe, on real phones. Fallback: system folder picker |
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
