# Android client (0.3.1)

Build with JDK 17, Gradle 8.9, and Android SDK Platform 35.

```sh
gradle -p android assembleDebug
```

Debug builds install on Android 11 and later. To update an existing release installation, sign the new APK with the same private release key used for that installation. Keep local SDK paths, signing material, and device credentials outside Git.

Register the phone in Desktop Agent Hub. Enter its WebSocket URL and device key, then enable Desktop Agent Hub in Android Accessibility and grant **Allow remote screen control** in the app. Battery exemption and the floating island are optional. Green labels indicate enabled permissions or options in the app.

The Android client checks for commands every 300 ms while control is ready and roughly once per second while control is unavailable. It sends action results without waiting for the next scheduled heartbeat. The server continues to check local control and enrollment for every command.

See [server-side setup](../server-side/README.md#android-tools-and-mcpjungle) for Android tools and gateway registration.
