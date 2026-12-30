# The signing key

Android installs an update only when it is signed with the same key as the installed app.
**Lose the key and nobody can update any more**: everyone would have to uninstall and start again.
**Leak the key and others can make updates that phones accept.** It never belongs in the repository.

## Create it (once, on your own PC)

`keytool` comes with Java. Run this in PowerShell, outside the project folder. It asks for a password:
use a long one made of letters and digits only, from your password manager.

```powershell
keytool -genkeypair -keystore "$HOME\wamove-release.keystore" -storetype PKCS12 -alias wamove -keyalg RSA -keysize 4096 -validity 12000 -dname "CN=WaMove"
```

Write down the fingerprint. It is not secret, and shows later whether a file is the right key:

```powershell
keytool -list -v -keystore "$HOME\wamove-release.keystore" -alias wamove
```

## Back it up before the first release

1. Put the file `wamove-release.keystore` and its password in your password manager.
2. Put a second copy of the file on a USB drive or disk that is not in the same place as the PC.
3. Test the backup: run the `-list` command on the copy and compare the SHA-256 fingerprint.

GitHub is not a backup. A secret can be replaced there, but never read again.

## Give it to GitHub

Copy the key as text:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME\wamove-release.keystore")) | Set-Clipboard
```

In the repository open Settings, Secrets and variables, Actions, and add three repository secrets:

| Name | Value |
|---|---|
| `KEYSTORE_BASE64` | the copied text |
| `KEYSTORE_PASSWORD` | the password |
| `KEY_ALIAS` | `wamove` |

Then clear the clipboard. Also add a tag rule for `v*` (Settings, Rules), so that only you can start a release.

## Make a release

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Write `whats-new/<version>.txt`, for example `whats-new/0.2.txt`. The app shows this text.
3. Commit, then tag the commit `v<version>` and push the tag.

GitHub runs the tests, signs the APK and publishes it with its SHA-256.

## Build a signed APK on the PC (optional)

Create `keystore.properties` in the project folder. Git ignores it.

```properties
storeFile=C:/Users/you/wamove-release.keystore
storePassword=...
keyAlias=wamove
```
