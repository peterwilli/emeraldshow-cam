# EmeraldShow Cam

<img src="docs/emeraldshow-cam-icon.png" alt="EmeraldShow Cam icon" width="128" height="128">

EmeraldShow Cam is a minimal Android camera app compatible with the DroidCam OBS plugin. It streams live MJPEG video over USB and runs locally without Google Play services.

## Use with OBS

1. Install the EmeraldShow Cam APK on your phone. Enable USB debugging, connect the phone with a USB data cable, and accept the debugging prompt.
2. Open EmeraldShow Cam, grant camera permission, and keep the app in the foreground. Stop the original DroidCam app first if it is using port 4747.
3. In OBS, open a DroidCam OBS source and select the phone's USB entry. You must select **MJPEG** as the video format.

USB video has been verified in OBS. The app selects a camera-supported resolution near 1280×720. The current build supports MJPEG video only.

## Build and check

Build with Android Studio or run `gradle :app:assembleDebug` with JDK 17 and Android SDK 35. The debug APK is written to `app/build/outputs/apk/debug/`.

The OBS plugin uses ADB to reach the app on device loopback port 4747. With the app open and ADB installed on the computer, run `python3 tools/check_usb.py` to validate MJPEG frames over USB.

## Browser controls

With the DroidCam source connected to EmeraldShow Cam over USB in OBS, the OBS plugin's existing ADB forward also serves the browser controls. Run `adb forward --list` on your computer and find the row for your phone that ends in `tcp:4747`. The middle column gives the local port. Open `http://127.0.0.1:PORT/` in your browser, replacing `PORT` with that number, to access the torch and zoom controls.

Torch availability and maximum digital zoom depend on the selected camera.
