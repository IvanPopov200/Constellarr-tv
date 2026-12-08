# Running on Android TV Devices & Emulators

## Local Android TV Emulator (Linux with KVM)

Install the emulator and an Android TV system image:

```sh
sdkmanager "emulator" "system-images;android-36;android-tv;x86_64"
echo "no" | avdmanager create avd --force -n constellarr_tv \
  -k "system-images;android-36;android-tv;x86_64" --device "tv_1080p"
```

Build and install the debug APK:

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

When connecting to a Constellarr server running on the host machine, use `http://10.0.2.2:8080` from inside the emulator (or reverse-forward with `adb reverse tcp:8080 tcp:8080` and connect to `http://127.0.0.1:8080`).

## Physical Android TV Hardware

1. On your Android TV / Google TV, enable **Settings → System → About → Android TV OS build** (click 7 times to enable Developer options).
2. Enable **Developer options → Network debugging** (or USB debugging).
3. Connect from your workstation:

```sh
adb connect <tv-ip>:5555
./gradlew assembleDebug
adb -s <tv-ip>:5555 install -r app/build/outputs/apk/debug/app-debug.apk
```

## What the Emulator Does Not Prove

The emulator decodes video in software and has no HDMI AVR audio path. Use it to verify 10-foot layout, D-pad focus choreography, overscan margins, onboarding, SSE live updates, and API flows. Verify codec direct play, HDR, frame-rate matching, and surround audio passthrough on physical Android TV hardware (see [PLAYER.md](PLAYER.md)).
