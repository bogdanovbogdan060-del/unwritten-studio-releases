# Stable APK signing

Android installs an update only if it is signed with the **same key** as the installed app. Until this
setup is done, every CI build is signed with a temporary key, so a new APK cannot be installed over an older
one (the phone reports "App not installed" / "package conflicts"). This also explains why an old version
of the app can stay on the phone after a newer APK was downloaded.

## One-time setup (about 3 minutes, no computer needed)

1. GitHub → repository → **Actions** → **generate-signing-key** → **Run workflow**.
2. Open the finished run → download the artifact **signing-key-PRIVATE** → open `README.txt`.
3. GitHub → **Settings → Secrets and variables → Actions → New repository secret**, add four secrets:
   `UNWRITTEN_KEYSTORE_B64`, `UNWRITTEN_KEYSTORE_PASSWORD`, `UNWRITTEN_KEY_PASSWORD`, `UNWRITTEN_KEY_ALIAS`
   (values in `README.txt`; `UNWRITTEN_KEYSTORE_B64` is the full content of `UNWRITTEN_KEYSTORE_B64.txt`).
4. Delete the artifact from the run page (it also expires automatically after 1 day). Keep a private
   backup of `unwritten.jks` and its password: losing them means future builds cannot update the app.
5. Re-run the **build** workflow. The log step "Signing key" says *Signing with the stable key*.

## On the phone, once

The installed app was signed with an old temporary key, so it must be **uninstalled once** (Settings →
Apps → UNWRITTEN STUDIO → Uninstall), then install the APK from the new build. This removes the app's
local data (projects, channels, downloaded models). After that, every later build installs as a normal
update and keeps all data. Each build also has a higher `versionCode` (100 + workflow run number).

The keystore is never committed to the repository.

## Which key signed which build

The permanent certificate (public fingerprint, safe to share):
`SHA-256 2f27c0abf5f3413b09af86f578de92d40c4e0719e45aaf152bade8584371768a` (`CN=UNWRITTEN STUDIO, O=UNWRITTEN`).
Since this was added, CI fails instead of publishing an APK signed with any other key.

The version shown in Android Settings → Apps → UNWRITTEN STUDIO tells you which key the installed app has:

| Installed version | Signed with | Can the current APK update it? |
|---|---|---|
| 0.1.0 | a throwaway debug key made by that CI runner | No |
| 0.2.6 – 0.2.16 | a throwaway debug key made by that CI runner (each build a different one) | No |
| 0.2.17 and later | the permanent key | Yes, data is kept |

The throwaway keys existed only on short-lived CI machines and no longer exist, so an app signed with one
can never be updated in place: Android requires the same key (or a rotation signed by the old key).

Check from a computer with `adb` (read-only, changes nothing):

    adb shell dumpsys package studio.unwritten.app | grep -E "versionCode|versionName|signatures|userId"
    adb shell pm path studio.unwritten.app
    adb pull <path printed above> installed.apk
    apksigner verify --print-certs installed.apk
