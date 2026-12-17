# SIPCV — Simple IP Camera Viewer

<img src="sipcv_logo.png" alt="SIPCV logo" width="300" height="300">

SIPCV is an Android app for opening your IP cameras from a single list. Add cameras by stream URL, ONVIF device address, or web page, organize them into locations, and tap a camera to open its viewer. SIPCV shows one camera at a time and runs on Android 8.0 or newer.

## Features

- **RTSP playback.** Open a camera's stream directly in the full-screen LibVLC viewer.
- **ONVIF media profiles.** Use the camera's ONVIF service to find its streams and choose a profile, such as the main stream or a lower-bandwidth substream.
- **Camera web pages.** Open an HTTP or HTTPS camera page in the app. Plain HTTP requires a local numeric IP address.
- **Camera organization.** Group cameras by location, edit or move them from **ADD/EDIT**, and remove cameras individually or in bulk.
- **Text import and credential storage.** Import a list of RTSP or ONVIF cameras from `sipcv.txt`. SIPCV encrypts saved camera credentials using Android Keystore and stores them separately from the camera list.

### Versions

Each version is a complete Android Studio project. Version 1.0 provides the features above. Version 1.1 adds the following features.

- **Pan, tilt, and zoom (PTZ).** Hold an on-screen arrow or zoom button to move a compatible ONVIF camera and release it to stop. For cameras added by RTSP, SIPCV looks for the ONVIF service at the same IP address.
- **Collapsible main menu.** Location groups start collapsed. Tap a location to show or hide its cameras.
- **QR import.** In **ADD/EDIT**, tap **Scan QR** to add cameras from `sipcv.txt` lines or an RTSP or ONVIF address.

Version 1.2 adds the following features.

- **Live video.** Late frames are dropped, and the viewer reconnects when the picture falls behind real time, so PTZ moves show as they happen. On by default.
- **Screenshots.** Tap **Screenshot** in the viewer to save the picture as a JPEG, in the phone's Download folder by default. In **Settings**, choose Main storage or an SD card, the Download, Pictures, or DCIM folder, and an optional subfolder, or pick any other folder. Android 11 and newer won't let the folder picker use the top of a storage or Download itself, so pick a folder inside them. See [Choose where screenshots are saved](sipcv_1.2/docs/USER_GUIDE.txt) in the user guide.
- **Settings.** A **Settings** button on the main menu, beside **ADD/EDIT** and **Help**, sets live video, the video buffer, and the screenshot folder.
- **PTZ step controls.** Tap an arrow or zoom button to move one step, or hold it for continuous movement.

| Version | Download | Android project |
| --- | --- | --- |
| **1.2** | [`sipcv_v1.2.apk`](sipcv_1.2/sipcv_v1.2.apk) | [`sipcv_1.2/source/`](sipcv_1.2/source/) |
| 1.1 | [`sipcv_v1.1.apk`](sipcv_1.1/sipcv_v1.1.apk) | [`sipcv_1.1/source/`](sipcv_1.1/source/) |
| 1.0 | [`sipcv_v1.0.apk`](sipcv_1.0/sipcv_v1.0.apk) | [`sipcv_1.0/source/`](sipcv_1.0/source/) |

See the [changelog](CHANGELOG.txt) for the version history.

## Install

Open an APK link above, use GitHub's download button, and open the file on your Android device. If Android asks, enable **Allow from this source** for the browser or file manager you used, then return to the installer. The published APKs use Android debug signing certificates.

The APKs are stored in Git LFS. If you cloned the repository and the APKs appear as small text files, install Git LFS and run `git lfs pull` from the repository root.

If Android blocks the installation because the developer is unverified, follow [Google's installation instructions](https://support.google.com/android/answer/17588095).

### Upgrading

Version 1.2 installs over 1.1 and keeps your cameras and logins.

Versions 1.1 and 1.2 use a different signing key from 1.0, so upgrading from 1.0 requires uninstalling 1.0 first. Uninstalling removes saved cameras and logins. Keep your original `sipcv.txt` and record any cameras or settings you added separately before uninstalling. Install the new version, then import the file and re-enter those settings.

## Add cameras

Open **ADD/EDIT → Add camera**, choose a type, and enter the camera address and login. For RTSP, enter the full stream URL. For ONVIF, enable ONVIF on the camera and enter its device address and service port. For HTML, enter the full camera page URL. Tap **Save**, then open the camera from the main menu.

To add several cameras, create a UTF-8 file named `sipcv.txt` with one camera per line and choose **ADD/EDIT → Import sipcv.txt**. These examples use private addresses and omit credentials.

```text
RTSP,Front Door,rtsp://192.168.1.21:554/ch0|Outside
ONVIF,Garage,192.168.1.20:8899|Downstairs
```

The user guide covers the full import format, camera logins, ONVIF profile selection, PTZ, and connection troubleshooting. [User guide](sipcv_1.2/docs/USER_GUIDE.txt)

## Build it yourself

All versions use Kotlin, Jetpack Compose, Material 3, and LibVLC. Versions 1.1 and later also use ZXing Android Embedded for QR scanning. Open the version's `source/` folder in Android Studio, or use the included Gradle wrapper with JDK 21 and the Android SDK. Install Android SDK Platform 36, Build Tools 35.0.0, and Platform Tools if you plan to use `adb`.

From the repository root on Linux or macOS, build the version you want.

```sh
# SIPCV 1.2
(cd sipcv_1.2/source && ./gradlew assembleDebug)

# SIPCV 1.1
(cd sipcv_1.1/source && ./gradlew assembleDebug)

# SIPCV 1.0
(cd sipcv_1.0/source && ./gradlew assembleDebug)
```

On Windows, open the version's `source` folder in a terminal and run `gradlew.bat assembleDebug`. Gradle writes the APK to `app/build/outputs/apk/debug/app-debug.apk` inside that version's `source/` folder.

To install the 1.2 build from the repository root, connect an Android device with USB debugging enabled and run the following with `adb` on your `PATH`. Use `sipcv_1.1` or `sipcv_1.0` in the path to install an older build.

```sh
adb devices
adb install -r sipcv_1.2/source/app/build/outputs/apk/debug/app-debug.apk
```

Android requires the same signing key for an in-place update. A locally built APK uses your local debug key by default. [Build and installation guide](sipcv_1.2/docs/BUILD.txt)

## Project documentation

- [Project overview](sipcv_1.2/docs/PROJECT.txt) covers the implementation and storage design.
- [Third-party software](sipcv_1.2/docs/THIRD_PARTY.md) lists LibVLC licensing and upstream source links.
- [App artwork](sipcv_1.2/docs/images/) contains the full-size logo and launcher images.
