# immich-picker

Browse an Immich library and pick photos or videos from stock Android apps that let you browse for media. No root is required for the app or its chooser integration.

## Install and connect

1. Download `app-release.apk` from a [GitHub Release](https://github.com/lewismartin7/immich-picker/releases) or the `immich-picker-release` artifact from a successful [Android APK workflow run](https://github.com/lewismartin7/immich-picker/actions/workflows/android.yml). Open `app-release.apk` on the phone, or enable USB debugging and run `adb install -r app-release.apk`. If you previously installed an older `app-debug.apk` signed with an ephemeral CI key, uninstall it once before installing the signed release APK; future signed builds update in place and preserve your Immich connection.
2. In Immich, create an API key with these read-only permissions: `user.read`, `album.read`, `asset.read`, `asset.view`, `asset.download`.
3. Open **Immich Picker**. Enter the server’s HTTPS URL (for example, `https://photos.example.com`) and the API key, then tap **Connect**. The phone must be able to reach the server and trust its TLS certificate. The app stores the connection encrypted with Android Keystore.

## Choose a photo or video on Pixel or Galaxy

In the app you’re attaching media to, open its file picker or look for **Browse**, **Files**, or **Other apps**. If Android shows the system Photo Picker first, open its overflow menu and select **Browse** if available. Choose **Immich Picker**, then use **Recent**, **Albums**, or filename **Search**.

A single tap chooses the item when the calling app asks for one. When it allows multiple, select the items and tap **Use [number] selected**. The app downloads the originals and gives the caller temporary read access to app-private cached files. Don’t rely on the returned URI for long-term storage.

This route depends on the calling app using Android’s `ACTION_GET_CONTENT` or `ACTION_PICK` intents for images or videos. Apps that only use Android’s `ACTION_PICK_IMAGES` or their own gallery don’t get this Browse integration. The intended devices are the Pixel 11 Pro and Galaxy S26; their hardware and manufacturer builds have not been tested.

### Native Android Photo Picker

The APK includes a `CloudMediaProvider` for Android 13+ and compatible older versions with R extension 3. Merely installing the APK doesn’t make it a selectable cloud source: [Android requires OEM nomination and server-side approval](https://developer.android.com/guide/topics/providers/cloud-media-provider#eligibility), and [AOSP MediaProvider filters the picker’s cloud choices by that allowlist](https://android.googlesource.com/platform/packages/providers/MediaProvider/+/refs/heads/main/src/com/android/providers/media/photopicker/util/CloudProviderUtils.java).

1. Start [Shizuku](https://shizuku.rikka.app/) (v13 or later). On a non-rooted phone, follow Shizuku’s wireless debugging instructions.
2. Open **Immich Picker → Connection → Photo Picker cloud media**. If you haven’t connected Immich yet, the same button is on the first screen.
3. Tap **Grant Shizuku access**, approve the request, then tap **Allowlist Immich Picker**.
4. Tap **Open Photo Picker settings** and select **Immich Picker** as the cloud provider.

Immich Picker uses Android’s local override for the Photo Picker allowlist when supported. If an override already exists, Immich Picker adds itself alongside the other providers without adding entries from the server list. This prevents a server refresh from replacing that one setting without disabling device-wide DeviceConfig sync. To undo it, start Shizuku again if needed and tap **Remove from allowlist**. This removes Immich Picker while keeping the other override entries. If Immich Picker created the override and it has not changed, undo clears it so Android uses its current server list again.

This is an unsupported Android override. On devices without the local override command, Immich Picker attempts a regular allowlist write, which Android may reset. Pixel and Galaxy firmware may reject the commands or disable Photo Picker cloud media. If a write fails, the dialog shows Android’s diagnostic output; if Immich Picker still doesn’t appear after reopening Photo Picker settings, use **Browse**. This setup only affects the system Photo Picker, not Google Photos’ own library.

### Pixel Camera review

Immich Picker can open content URIs from camera or gallery apps that send an implicit review/open intent. It shows the passed photo or video (swipe when more than one is supplied) and has an **Immich library** button.

Google Pixel Camera builds are [reported to send review directly to Google Photos](https://github.com/skyracer2012/google-pixel-camera-to-immich#technical-details), not to Android’s default-handler chooser. There is no supported setting to redirect that explicit request to this APK on stock Pixel. Do not disable Google Photos expecting this app to replace it. Instead, use **Share → Immich Picker** from the camera preview or Photos when offered, or use **Open with → Immich Picker** from another gallery or file manager. These paths view the local capture; they do not upload it to Immich.

## Build

Use JDK 17, Android SDK Platform 37.0 and Build Tools 36.0.0. The minimum supported Android version is Android 11 (API 30).

```sh
./gradlew assembleDebug testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Release signing and versioning

CI assigns a monotonically increasing `versionCode` from `github.run_number` (and strips the leading `v` from `v*` tags for `versionName`). To sign release APKs consistently in GitHub Actions without committing a keystore, generate a keystore once and store it in repository **Settings → Secrets and variables → Actions**:

```sh
keytool -genkeypair -v -keystore immich-picker-release.jks -storetype PKCS12 \
  -alias immich-picker -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Immich Picker"
base64 -w 0 immich-picker-release.jks
```

Add these four Actions secrets:

- `SIGNING_KEYSTORE_BASE64`: single-line base64 output of the `.jks` file
- `SIGNING_STORE_PASSWORD`: keystore password
- `SIGNING_KEY_ALIAS`: key alias (for example, `immich-picker`)
- `SIGNING_KEY_PASSWORD`: key password (same as keystore password for PKCS12)

Keep a backup of the `.jks` file and passwords outside the repository. Local release builds accept the same values via `SIGNING_STORE_FILE`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`, `VERSION_CODE`, and `VERSION_NAME` environment variables (or matching Gradle properties).
