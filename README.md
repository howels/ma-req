# MA-REQ

An Android app that measures a room through a Music Assistant player and a calibrated USB microphone, then applies or exports a parametric EQ preset or a convolution impulse response for that player.

The measurement design is in [DESIGN.md](DESIGN.md).

<p>
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="280" alt="Measure with example response graph" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="280" alt="Setup connection to Music Assistant" />
</p>

## Licence

MA-REQ is free software under the [GNU General Public License v3.0](LICENSE) (or any later version).

## Usage

### Connect Music Assistant

1. In Music Assistant, create a long-lived token under Settings → Profile (or use a username and password).
2. Install the app. Open **Setup**, or tap **Connect** on Measure when credentials are incomplete.
3. Pick a server discovered on the LAN, or enter the host and API port. Prefix the host with `https://` for TLS; a plain address stays cleartext. The app prefers an IPv4 on the same subnet as the phone when several addresses are advertised.
4. Authenticate with the token, or with username and password. The session or long-lived token is stored encrypted; the password is not stored.
5. Choose the player. On Measure, set the sweep volume when a player is selected.
6. In Setup, choose the sweep source:
   - **This phone (HTTP)** (default): the phone serves a FLAC sweep over the LAN. Music Assistant must be able to open a TCP connection to the phone (not loopback).
   - **Music Assistant file**: play a stereo 48 kHz file the server already indexes.
   - **Sendspin**: the phone dials Music Assistant’s native Sendspin port (`8927`) and appears under Players. By default the app pairs with the same login used for Connect; Setup can turn automatic pairing off and use the pairing token instead. After pairing, the phone stores a long-term secret and reconnects without pairing again.

Use **Edit connection** on Setup to change host or credentials after a successful connect.

### Connect microphone

1. Plug in a USB measurement microphone (Dayton Audio iMM-6C / UMM-6, or miniDSP UMIK-1 / UMIK-2).
2. On Setup, grant microphone permission if asked, then refresh inputs and select the device. If Android shows a generic USB name, choose the model (a UMIK whose product string contains the model is selected automatically).
3. Enter the serial printed on the microphone and tap **Download factory calibration**, or import a Room EQ Wizard–style `.txt` by hand. Factory download is optional and contacts the manufacturer once; the file is then stored offline for that model and serial.

### Measure

Measure is split into **Current setup**, **Capture**, and **Output** (plus **Review** after a result).

1. Confirm server, player, microphone, and sweep source under Current setup. Tap **Connect** if the session is down and credentials are already filled.
2. Under Capture, optionally enable **Apply EQ to the player after measure** (needs a login with `config.players.write`) and **Temporarily disable Music Assistant DSP** for a clean first sweep.
3. Optional advanced options (phone HTTP only): separate left/right sweeps, multi-position average (1–3 seats), and multi-level compression / null guardrails.
4. Optional: **Keep full capture for export** before measuring, or **Import capture zip** later to rebuild without a new sweep.
5. Under Output, choose **Parametric EQ** or **Convolution IR**, a target (Flat, Harman, or B&K 5128, relative to 1 kHz), band count and max boost, and whether to taper bass boost.
6. Tap **Measure**. After a successful fit, change Output options and tap **Generate room EQ** to rebuild from the retained capture (no new sweep).
7. Optional: **Refine** (parametric EQ and phone HTTP only) remeasures with the remembered bands in the stimulus. **Review with EQ applied** plays the sweep again with DSP left as you set it and reports remaining deviation.

Stereo L/R, multi-position, multi-level, and in-app refine need the phone HTTP sweep source. Absolute SPL and mixed-phase FIR are out of scope.

### Load preset

**Apply to player** writes the selected deliverable over the Music Assistant API when the login has `config.players.write` (admins do). Parametric apply enables Parametric EQ and disables convolution on that player; convolution apply uploads the WAV, enables Convolution, and disables parametric EQ so both are not combined.

**Export / Share** writes an APO text file for parametric EQ, or a WAV for convolution, for manual import.

In Music Assistant, for parametric EQ: open the player → DSP → Parametric EQ → Import APO/REW Preset. The file replaces the bands on all channels; a non-zero preamp is applied with them. For convolution: open the player → DSP → add Convolution → Manage IR Files (or use Apply to player to upload and attach).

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
