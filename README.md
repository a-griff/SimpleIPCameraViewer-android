# SIPCV — Simple IP Camera Viewer

<img src="build-it-yourself/app/src/main/res/drawable-nodpi/sipcv_logo.png" alt="SIPCV logo" width="300" height="300">

SIPCV is an Android app for viewing IP cameras. It supports RTSP streams, ONVIF cameras, and organizing cameras into groups.

## Install

[Download sipcv_v1.apk](https://github.com/a-griff/SimpleIPCameraViewer-android/raw/refs/heads/main/sipcv_v1.apk) and open it on your Android device to install SIPCV 1.0.

## Build it yourself

Open [`build-it-yourself/`](build-it-yourself/) in Android Studio, or build from a local clone.

```sh
cd build-it-yourself
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk` inside `build-it-yourself/`.
