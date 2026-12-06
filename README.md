# SIPCV — Simple IP Camera Viewer
<p align="center">
<img src="build-it-yourself/app/src/main/res/drawable-nodpi/sipcv_logo.png" alt="SIPCV logo" width="300" height="300">
</p>

SIPCV is an Android app for viewing IP cameras. It supports RTSP streams, ONVIF cameras, and organizing cameras into groups.

## Install

[Download sipcv_v1.apk](https://github.com/a-griff/SimpleIPCameraViewer-android/raw/refs/heads/main/sipcv_v1.apk) and open it on your Android device to install SIPCV 1.0.

SIPCV is distributed here on GitHub. If Android asks, tap **Settings** and enable **Allow from this source** for the browser or file manager you used to open the APK. Then return to the installer and tap **Install**.

If Android blocks the installation because the developer is unverified, follow [Google’s instructions for enabling the required setting in Developer options](https://support.google.com/android/answer/17588095).


## Build it yourself

Open [`build-it-yourself/`](build-it-yourself/) in Android Studio, or build from a local clone.

```sh
cd build-it-yourself
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk` inside `build-it-yourself/`.

## WORRIED ABOUT SPYWARE/VIRUSES?

Full source code is provided in the [build-it-yourself](build-it-yourself/). You can verify the cleanliness yourself.
