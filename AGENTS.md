# EmeraldShow Cam

EmeraldShow Cam is a minimal standalone Android camera app that streams MJPEG over USB to the DroidCam OBS plugin.

- Use Android platform APIs. Keep Google Play licensing, billing, and account checks out of the app.
- Use public documentation and public interoperability interfaces for compatibility work. Keep third-party APKs, extracted code or assets, and analysis artifacts out of this project.
- Preserve USB compatibility through ADB port forwarding to device loopback port 4747.
- Build with `gradle :app:assembleDebug` using JDK 17 and Android SDK 35. With the app open on an authorized USB device, use `python3 tools/check_usb.py` to validate MJPEG framing.
- The user handles OBS playback tests. Do not launch OBS or change its settings.
