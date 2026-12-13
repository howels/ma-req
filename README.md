# Room EQ

An Android app that measures a room through a Music Assistant player and a calibrated USB microphone, then exports an Equalizer APO preset for that player’s parametric EQ.

The measurement design is in [DESIGN.md](DESIGN.md).

## Build

The project needs JDK 17 or 21, and an Android SDK with platform 35.

```bash
export JAVA_HOME=/path/to/jdk-21
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew :measure:test :app:assembleDebug
```

`local.properties` is not part of the source tree.

### Podman

`android-roomeq-dev` is the reusable master image. It holds Temurin JDK 21, Android SDK platform 35, and Gradle 8.11.1. Build it once and keep the tag. Each build starts a disposable container from that image (`podman run --rm`). Only the source tree is bind-mounted at `/workspace`. Tools are not reinstalled per build.

```bash
podman build -t android-roomeq-dev .
docker/roomeq-gradle :measure:test :app:assembleDebug
```

A shell from the same image:

```bash
podman run --rm -it -v "$PWD:/workspace:Z" -w /workspace android-roomeq-dev bash
```

**One-shot package**: build target `export` and write `RoomEq-debug.apk` into the current directory. The image build runs the unit tests and `assembleDebug`.

```bash
podman build --target export -o type=local,dest=. .
```

`:Z` on the source bind mount is for SELinux hosts. Drop it on systems that do not use SELinux labels on bind mounts.

### Emulator

An AVD named `roomeq_api35` can run the debug APK. Music Assistant on the host is reached with `adb reverse tcp:8095 tcp:8095`. The app detects the emulator and serves the sweep on `127.0.0.1:18765`, so the host also needs `adb forward tcp:18765 tcp:18765`. `tools/mass_stub.py` is a minimal WebSocket stand-in for connect and measure smoke tests.

## Measure

1. In Music Assistant, create a long-lived token under Settings → Profile.
2. Install the debug build. Open the Setup tab. The app browses mDNS for `_mass._tcp` and lists Music Assistant servers on the LAN; you can also enter the host and port `8095` by hand. Authenticate with a long-lived token from Settings → Profile, or with a username and password. Prefix the host with `https://` when Music Assistant is served with TLS. A plain address uses cleartext.
3. Choose the player. Set the volume you want for the sweep.
4. Connect the microphone. The iMM-6C is USB-C. If Android shows a generic USB audio name, choose Dayton Audio iMM-6C. A UMIK whose name contains the model is selected on its own.
5. Import that microphone’s calibration `.txt`.
6. Leave “Bypass DSP while measuring” on for the first sweep.
7. Measure. By default the phone serves a FLAC sweep over HTTP, and Music Assistant plays it. Setup can instead send the sweep as a Sendspin client uplink. That path needs the phone paired as a Sendspin source, and this build stops rather than falling back to HTTP when the Noise handshake is required. A Music Assistant file URI, and Flat/Harman/B&K EQ targets, are still deferred.
8. Import the APO preset into the player’s parametric EQ and leave it enabled.
9. Review with EQ applied. The sweep runs again with that EQ in the path. The result is the deviation that remains.

## Load the preset

Export APO preset writes `music_assistant_eq_settings_<player>_<date>.txt`.

In Music Assistant, open the player, then DSP, then Parametric EQ, and choose Import APO/REW Preset. The file replaces the bands on all channels. A non-zero preamp is applied with them.
