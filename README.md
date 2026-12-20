# immich-picker

Browse an Immich library and pick photos or videos from stock Android apps that let you browse for media. No root is required for the app or its chooser integration.

## Install and connect

1. Download the `immich-picker-debug` artifact from a successful [Android APK workflow run](https://github.com/lewismartin7/immich-picker/actions/workflows/android.yml) and unzip it. Open `app-debug.apk` on the phone, or enable USB debugging and run `adb install -r app-debug.apk`.
2. In Immich, create an API key with these read-only permissions: `user.read`, `album.read`, `asset.read`, `asset.view`, `asset.download`.
3. Open **Immich Picker**. Enter the server’s HTTPS URL (for example, `https://photos.example.com`) and the API key, then tap **Connect**. The phone must be able to reach the server and trust its TLS certificate. The app stores the connection encrypted with Android Keystore.

## Choose a photo or video on Pixel or Galaxy

In the app you’re attaching media to, open its file picker or look for **Browse**, **Files**, or **Other apps**. If Android shows the system Photo Picker first, open its overflow menu and select **Browse** if available. Choose **Immich Picker**, then use **Recent**, **Albums**, or filename **Search**.

A single tap chooses the item when the calling app asks for one. When it allows multiple, select the items and tap **Use [number] selected**. The app downloads the originals and gives the caller temporary read access to app-private cached files. Don’t rely on the returned URI for long-term storage.

This route depends on the calling app using Android’s `ACTION_GET_CONTENT` or `ACTION_PICK` intents for images or videos. Apps that only use Android’s `ACTION_PICK_IMAGES` or their own gallery don’t get this Browse integration. The intended devices are the Pixel 11 Pro and Galaxy S26; their hardware and manufacturer builds have not been tested.

### Native Android Photo Picker

The APK includes a `CloudMediaProvider` for Android 13+ and compatible older versions with R extension 3. Merely installing the APK doesn’t make it a selectable cloud source: [Android requires OEM nomination and server-side approval](https://developer.android.com/guide/topics/providers/cloud-media-provider#eligibility), and [AOSP MediaProvider filters the picker’s cloud choices by that allowlist](https://android.googlesource.com/platform/packages/providers/MediaProvider/+/refs/heads/main/src/com/android/providers/media/photopicker/util/CloudProviderUtils.java). Use **Browse** on stock phones where Immich Picker isn’t eligible.

For development, a non-root ADB shell on the Android 16 Google Play emulator accepted a temporary allowlist override and showed **Immich Picker** in Photo Picker settings. This is not a supported stock-phone setup; Pixel and Galaxy firmware may reject or overwrite the setting. On a test device, you can preserve the original list and append the app:

```sh
previous=$(adb shell device_config get mediaprovider allowed_cloud_providers | tr -d '\r')
existing=$previous
[ "$existing" = "null" ] && existing=
adb shell device_config put mediaprovider allowed_cloud_providers \
  "${existing:+$existing,}app.immichpicker,app.immichpicker.cloud"
adb shell am start -a android.provider.action.PICK_IMAGES_SETTINGS
```

If the setting is rejected or the app isn’t listed after reopening the settings screen, use **Browse**. To undo the test, restore `$previous` in the same shell, or delete the override if the previous value was `null`:

```sh
if [ "$previous" = "null" ]; then
  adb shell device_config delete mediaprovider allowed_cloud_providers
else
  adb shell device_config put mediaprovider allowed_cloud_providers "$previous"
fi
```

### Pixel Camera review

Immich Picker can open content URIs from camera or gallery apps that send an implicit review/open intent. It shows the passed photo or video (swipe when more than one is supplied) and has an **Immich library** button.

Google Pixel Camera builds are [reported to send review directly to Google Photos](https://github.com/skyracer2012/google-pixel-camera-to-immich#technical-details), not to Android’s default-handler chooser. There is no supported setting to redirect that explicit request to this APK on stock Pixel. Do not disable Google Photos expecting this app to replace it. Instead, use **Share → Immich Picker** from the camera preview or Photos when offered, or use **Open with → Immich Picker** from another gallery or file manager. These paths view the local capture; they do not upload it to Immich.

## Build

Use JDK 17, Android SDK Platform 37.0 and Build Tools 36.0.0. The minimum supported Android version is Android 11 (API 30).

```sh
./gradlew assembleDebug testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
