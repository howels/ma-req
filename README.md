# MA-REQ

An Android app that measures a room through a Music Assistant player and a calibrated USB microphone, then applies or exports a parametric EQ preset for that player.

The measurement design is in [DESIGN.md](DESIGN.md).

## Licence

MA-REQ is free software under the [GNU General Public License v3.0](LICENSE) (or any later version).

## Build

The project needs JDK 17 or 21, and an Android SDK with platform 35.

```bash
make
```

That writes `RoomEq-debug.apk` in the repository root. With Podman on `PATH`, `make` starts (or reuses) the persistent `android-roomeq-dev` container and runs Gradle there, leaving the daemon running. Without Podman it calls `./gradlew` on the host.

```bash
make test          # :measure:test and :app:testDebugUnitTest
make release       # Fastlane phoneScreenshots on the AVD, then RoomEq-release.apk
make release-apk   # RoomEq-release.apk only (:app:assembleRelease)
make screenshots   # rewrite fastlane phoneScreenshots (debug APK + roomeq_api35)
make gradle-apk    # host Gradle only, even when Podman is installed
make image         # rebuild the toolchain image and replace the container
make dev-shell     # bash in the persistent container
make dev-down      # remove the container; the image stays
make clean
```

```bash
export JAVA_HOME=/path/to/jdk-21
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew :measure:test :app:assembleDebug :app:assembleRelease
```

GitHub Actions runs the same tests plus `assembleDebug` and `assembleRelease` on every push and pull request, then uploads both root APKs as artefacts.

Debug and (by default) release APKs are signed with `keystore/debug.keystore` so Podman, host Gradle, and CI produce the same signature. Android then replaces the installed app without wiping preferences. A build signed with a different key still requires uninstall first; that includes every APK produced before this keystore was pinned. For a private production keystore set `ROOMEQ_RELEASE_STORE_FILE`, `ROOMEQ_RELEASE_STORE_PASSWORD`, `ROOMEQ_RELEASE_KEY_ALIAS`, and `ROOMEQ_RELEASE_KEY_PASSWORD`. F-Droid rebuilds from source and signs with its own key.

Store listing text and graphics for F-Droid live under `fastlane/metadata/android/en-US/`.
`make release` (or `make screenshots`) regenerates `featureGraphic.png`, installs a debug build on `roomeq_api35`, loads the example response graph, seeds Setup with `music.example`, and writes `phoneScreenshots/1.png` and `2.png` cropped to at most 2:1. Needs Pillow (`pip install Pillow`), the repo SDK under `.android-sdk`, and the AVD from `tools/run-emulator.sh`. CI still builds APKs without the emulator.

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

An AVD named `roomeq_api35` can run the debug APK against `tools/mass_stub.py` (`adb reverse` for the stub port). Start it with `tools/run-emulator.sh`. Store screenshots use the same AVD through `tools/capture-store-screenshots.py`. The sweep URL must be an address Music Assistant can open, not loopback on the phone. On a physical phone that is this device’s Wi-Fi address. On an emulator that address is not reachable from Music Assistant, so set Sweep host to the computer’s address, run `adb forward` for the sweep port, and relay that port onto the computer’s LAN interface if needed. `adb forward` alone listens on loopback only.

## Measure

1. In Music Assistant, create a long-lived token under Settings → Profile.
2. Install the debug build. Open the Setup tab. The app lists Music Assistant servers found on the local network and prefers an address on the same subnet as the phone when several are advertised. You can also enter the host and the Music Assistant API port by hand. Authenticate with a long-lived token from Settings → Profile, or with a username and password. Prefix the host with `https://` when Music Assistant is served with TLS. A plain address uses cleartext.
3. Choose the player. Set the volume you want for the sweep.
4. Connect the microphone. The iMM-6C is USB-C. If Android shows a generic USB audio name, choose Dayton Audio iMM-6C. A UMIK whose name contains the model is selected on its own.
5. Enter the serial printed on the microphone and fetch the factory `.txt`. iMM-6C uses Dayton’s iMM-6 lookup. UMIK files are the 0-degree set. You can still import a file by hand.
6. Leave “Bypass DSP while measuring” on for the first sweep.
7. Choose Flat, Harman, or B&K 5128 on Measure (relative to 1 kHz, not absolute SPL). By default the phone serves a FLAC sweep over HTTP. Setup can instead play a stereo 48 kHz file Music Assistant already indexes, or send the sweep as a Sendspin client uplink. For Sendspin, select that source while connected: the phone dials Music Assistant’s native Sendspin port (`8927`) so the device appears under Players (this is not mDNS discovery of the phone). By default the app pairs automatically with the same Music Assistant login used for Connect (a normal Profile token can configure players). Setup can turn automatic pairing off and use the pairing token instead. Measure then plays the live input. After pairing, the phone stores the long-term secret and reconnects without pairing again.
8. Apply the APO preset to the player (Apply to player when your Music Assistant login has `config.players.write`), or export/import it by hand, and leave parametric EQ enabled. Optional: turn on Apply EQ to the player after measure so a successful fit writes the bands automatically.
9. Optional: Refine on Measure applies the remembered PEQ to the phone HTTP sweep and measures again without importing the preset between passes. Sendspin and Music Assistant file sources cannot refine in-app.
10. Review with EQ applied. The sweep runs again with that EQ in the path. The result is the deviation that remains.

## Load the preset

Apply to player writes the peaking bands and preamp into the selected player’s DSP over the API when the login has `config.players.write` (admins do). Export APO preset still writes `music_assistant_eq_settings_<player>_<date>.txt` for manual import.

In Music Assistant, open the player, then DSP, then Parametric EQ, and choose Import APO/REW Preset. The file replaces the bands on all channels. A non-zero preamp is applied with them.
