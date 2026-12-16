# SIPCV — Simple IP Camera Viewer

<img src="sipcv_1.1/docs/images/sipcv_logo_full.png" alt="SIPCV logo" width="300" height="300">

SIPCV is an Android app for viewing IP cameras. It supports RTSP streams, ONVIF cameras, and camera web pages, and organizes cameras into collapsible location groups.

## What's in this repository

| Version | APK | Android project |
| --- | --- | --- |
| **1.1** | [`sipcv_v1.1.apk`](sipcv_1.1/sipcv_v1.1.apk) | [`sipcv_1.1/source/`](sipcv_1.1/source/) |
| 1.0 | [`sipcv_v1.0.apk`](sipcv_1.0/sipcv_v1.0.apk) | [`sipcv_1.0/source/`](sipcv_1.0/source/) |

The 1.1 documentation includes the [user guide](sipcv_1.1/docs/USER_GUIDE.txt), [build guide](sipcv_1.1/docs/BUILD.txt), [project overview](sipcv_1.1/docs/PROJECT.txt), and [app artwork](sipcv_1.1/docs/images/).

## New in 1.1

- **Pan, tilt, and zoom.** Cameras with ONVIF PTZ get on-screen arrow and zoom buttons. This works for cameras added by their RTSP address too: SIPCV finds the camera's ONVIF service at the same IP.
- **Collapsible main menu.** Each location is a button that shows or hides its cameras and is highlighted while open. All locations start collapsed.
- **Scan QR.** Add cameras from a QR code holding `sipcv.txt` lines or a camera address.

See the [changelog](CHANGELOG.txt) for the full list of changes.

## Install

[Download sipcv_v1.1.apk](sipcv_1.1/sipcv_v1.1.apk) (use the download button on that page) and open it on your Android device. SIPCV needs Android 8.0 or newer. The APK is signed with an Android debug certificate.

Both APKs are stored in Git LFS. If you cloned the repository and the APKs appear as small text files, install Git LFS and run `git lfs pull` from the repository root.

SIPCV is distributed here on GitHub. If Android asks, tap **Settings** and enable **Allow from this source** for the browser or file manager you used to open the APK. Then return to the installer and tap **Install**.

If Android blocks the installation because the developer is unverified, follow [Google's instructions for enabling the required setting in Developer options](https://support.google.com/android/answer/17588095).

### Upgrading from 1.0

Version 1.1 is signed with a different key from 1.0, so Android can't install it over 1.0 and reports "App not installed". Keep your `sipcv.txt`, uninstall SIPCV 1.0, install 1.1, then import `sipcv.txt` again. Uninstalling removes the saved cameras and logins.

## Build it yourself

The 1.1 source is in [`sipcv_1.1/source/`](sipcv_1.1/source/). Open that folder in Android Studio, or build from a local clone with JDK 21 and the Android SDK (platform 36, build tools 35.0.0):

```sh
cd sipcv_1.1/source
./gradlew assembleDebug
```

The debug APK is written to `sipcv_1.1/source/app/build/outputs/apk/debug/app-debug.apk`. See the [build guide](sipcv_1.1/docs/BUILD.txt) for setup, SDK packages, and installing with `adb`.

## WORRIED ABOUT SPYWARE/VIRUSES?

You can inspect the [SIPCV 1.1 source](sipcv_1.1/source/) and compile your own APK.

See [Third-party software](sipcv_1.1/docs/THIRD_PARTY.md) for LibVLC licensing and upstream source links.
