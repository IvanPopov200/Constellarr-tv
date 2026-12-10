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
adb -s <tv-ip>:5555 shell getprop ro.product.cpu.abi   # armeabi-v7a or arm64-v8a
tools/libvlc/build.sh                                  # once: the patched libVLC, see PLAYER.md
./gradlew assembleDebug -PsplitApks=true -PdebugIdSuffix=true
adb -s <tv-ip>:5555 install -r app/build/outputs/apk/debug/app-<abi>-debug.apk
```

- `-PsplitApks=true` builds one APK per ABI beside the universal one, which is over 200 MB and slow to send to a TV over Wi-Fi.
- `-PdebugIdSuffix=true` installs the debug build as `app.constellarr.tv.debug`, beside a signed release instead of in its place. It is a separate app with its own sign-in.
- Some TVs drop the ADB connection within seconds while in standby. Install while the TV is on.

## What the Emulator Does Not Prove

The emulator decodes video in software and has no HDMI AVR audio path. Use it to verify 10-foot layout, D-pad focus choreography, overscan margins, onboarding, SSE live updates, and API flows. A universal build also runs the published x86_64 libVLC there, not the patched ARM one, and a screenshot does not show what a TV's hardware video plane shows. Verify codec direct play, HDR, picture corruption, dropped frames, and surround audio passthrough on physical Android TV hardware (see [PLAYER.md](PLAYER.md)).
