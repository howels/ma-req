# Room EQ

An Android app that measures a room through a Music Assistant player and a calibrated USB microphone, then exports an Equalizer APO preset for that player’s parametric EQ.

The measurement design is in [DESIGN.md](DESIGN.md).

## Build

The project needs JDK 17 or 21, and an Android SDK with platform 35.

```bash
make
```

That writes `RoomEq-debug.apk` in the repository root. With Podman on `PATH`, `make` starts (or reuses) the persistent `android-roomeq-dev` container and runs Gradle there, leaving the daemon running. Without Podman it calls `./gradlew` on the host.

```bash
make test          # :measure:test and :app:testDebugUnitTest
make gradle-apk    # host Gradle only, even when Podman is installed
make image         # rebuild the toolchain image and replace the container
make dev-shell     # bash in the persistent container
make dev-down      # remove the container; the image stays
make clean
```

```bash
export JAVA_HOME=/path/to/jdk-21
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew :measure:test :app:assembleDebug
```

GitHub Actions runs the same tests and `assembleDebug` on every push and pull request, then uploads `RoomEq-debug.apk` as the `RoomEq-debug` artefact.

Debug APKs are signed with `keystore/debug.keystore` so Podman, host Gradle, and CI produce the same signature. Android then replaces the installed app without wiping preferences. A build signed with a different key still requires uninstall first; that includes every APK produced before this keystore was pinned.

`local.properties` is not part of the source tree.

### Podman

`android-roomeq-dev` is the reusable master image. It holds Temurin JDK 21, Android SDK platform 35, Build-Tools 34 and 35, and Gradle 8.11.1. Build it once and keep the tag. Local Gradle runs in a persistent container of that name. The Gradle daemon and `ANDROID_HOME` stay in that container between `make` invocations. Only the source tree is bind-mounted at `/workspace`. `make image` rebuilds the image and replaces the container. `make dev-down` removes the container and leaves the image.

Cursor and VS Code can attach the same Dockerfile through `.devcontainer/devcontainer.json`.

```bash
podman build -t android-roomeq-dev .
docker/roomeq-gradle :measure:test :app:assembleDebug
make dev-shell
```

**One-shot package**: build target `export` and write `RoomEq-debug.apk` into the current directory. The image build runs the unit tests and `assembleDebug`.

```bash
podman build --target export -o type=local,dest=. .
```

`:Z` on the source bind mount is for SELinux hosts. Drop it on systems that do not use SELinux labels on bind mounts.

### Emulator

An AVD named `roomeq_api35` can run the debug APK against `tools/mass_stub.py` on the host (`adb reverse tcp:8095 tcp:8095`). The sweep URL never uses `127.0.0.1`: Music Assistant must open a TCP connection to the device that serves the FLAC. On a physical phone that is the Wi-Fi address. On the emulator, QEMU NAT (`10.0.2.15`) is unreachable from Music Assistant on the LAN, so set Sweep host to the computer's LAN address, run `adb forward tcp:18765 tcp:18765`, and relay that port onto the LAN interface if needed (`socat` or equivalent). `adb forward` alone listens on loopback only.

## Measure

1. In Music Assistant, create a long-lived token under Settings → Profile.
2. Install the debug build. Open the Setup tab. The app browses mDNS for `_mass._tcp` and lists Music Assistant servers on the LAN. If the announcement includes both a cluster pod address and a LAN address, the app picks the address on the same subnet as the phone. You can also enter the host and port `8095` by hand. Authenticate with a long-lived token from Settings → Profile, or with a username and password. Prefix the host with `https://` when Music Assistant is served with TLS. A plain address uses cleartext.
3. Choose the player. Set the volume you want for the sweep.
4. Connect the microphone. The iMM-6C is USB-C. If Android shows a generic USB audio name, choose Dayton Audio iMM-6C. A UMIK whose name contains the model is selected on its own.
5. Enter the serial printed on the microphone and fetch the factory `.txt`. iMM-6C uses Dayton’s iMM-6 lookup. UMIK files are the 0-degree set. You can still import a file by hand.
6. Leave “Bypass DSP while measuring” on for the first sweep.
7. Choose Flat, Harman, or B&K 5128 on Measure (relative to 1 kHz, not absolute SPL). By default the phone serves a FLAC sweep over HTTP. Setup can instead play a stereo 48 kHz file Music Assistant already indexes, or send the sweep as a Sendspin client uplink. Sendspin needs the phone paired as a Sendspin source. This build stops rather than falling back to HTTP when the Noise handshake is required.
8. Import the APO preset into the player’s parametric EQ and leave it enabled.
9. Optional: Refine on Measure applies the remembered PEQ to the phone HTTP sweep and measures again without importing the preset between passes. Sendspin and Music Assistant file sources cannot refine in-app.
10. Review with EQ applied. The sweep runs again with that EQ in the path. The result is the deviation that remains.

## Load the preset

Export APO preset writes `music_assistant_eq_settings_<player>_<date>.txt`.

In Music Assistant, open the player, then DSP, then Parametric EQ, and choose Import APO/REW Preset. The file replaces the bands on all channels. A non-zero preamp is applied with them.
