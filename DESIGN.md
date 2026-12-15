# MA-REQ

The app measures a loudspeaker and the room together. Music Assistant plays a sweep on the chosen player. The phone records it with a calibrated microphone. Measure offers one deliverable at a time: a parametric EQ (APO text / Music Assistant Parametric EQ) or a minimum-phase convolution impulse response (WAV for Music Assistant Convolution). Apply to player enables the chosen path and disables the other on that player so both are not combined. A second sweep, taken with the correction enabled, reports the deviation that remains.

## Signal path

1. The phone generates a 12 second exponential sine sweep from 20 Hz to 20 kHz. The phone HTTP source encodes it as a stereo 16-bit FLAC peaking at −3 dBFS by default. Both channels normally carry the same sweep, so the pair is measured as one source. Optional separate left and right sweeps put the stimulus on one channel and silence on the other. Multi-level guardrails lower the digital peak (−9 dBFS and −15 dBFS) at the same Music Assistant volume so compression and fixed nulls can be mapped. FLAC is lossless; Farina deconvolution still sees sample-accurate PCM after Music Assistant decodes the file. The Music Assistant file source uses the generated sweep only for analysis.
2. With the phone HTTP source, the phone serves that FLAC as `audio/flac`. The server listens on every interface and answers several downloads at once, because Music Assistant fetches the file more than once before it will play. The path is a fresh identifier for each measurement. The advertised host is this device’s address at measurement start, or Setup’s optional sweep host override when that address is not reachable (an emulator). Loopback is rejected: Music Assistant would request the file from itself and find nothing to play. The Music Assistant file source does not serve this URL.
3. The app calls `player_queues/play_media` with the sweep URL, or with the Music Assistant file URI, and `option` `replace`. The queue id is the player id.
4. Recording starts before playback. The capture is the sweep length, plus 8 seconds for Music Assistant to start, plus 3 seconds of decay.
5. Convolution with the Farina inverse sweep produces the impulse response. The impulse peak absorbs the delay of Music Assistant, the player, and the room.
6. A window from 2 ms before the peak to 500 ms after it is transformed, smoothed at one-sixth octave, and corrected by the microphone calibration. The curve is normalised to 0 dB at 1 kHz.
7. A fitter places peaking bands against the selected target. The default is up to 16 bands, a 9 dB boost ceiling, and a 12 dB cut ceiling. Gain follows the remaining error, so later bands are often smaller than the ceiling. Measure can raise the band count to 24 and the boost ceiling to 12 dB, or lower both. The preamp is the negative of any net boost, so the chain does not raise the peak digital level.

## Stereo, multi-position, and multi-level

These options need the phone HTTP sweep source. Sendspin and Music Assistant file URIs stay mono-pair at one level and one seat.

**Stereo L/R.** Measure plays a left-only FLAC, then a right-only FLAC, with the microphone fixed. Each channel is fitted on its own. The response graph and the Music Assistant Apply to player path use the power average of the two spectra (shared parametric EQ). The exported APO text uses `Channel: L` and `Channel: R` blocks for tools that honour per-channel lines. Music Assistant Import APO/REW Preset without a channel selector still expects a shared preset; use Apply to player or a mono export when the player cannot take separate channels.

**Multi-position.** Measure stores one capture per seat (1–3). After the last seat, spectra that share the frequency grid are power-averaged, then fitted once. Optional DSP bypass stays off across the session until the fit finishes or the operator cancels. Clearing the session drops stored seats without writing a preset.

**Multi-level guardrail.** At each seat (and each stereo channel when stereo is on), Measure captures at 0 dB, −6 dB, and −12 dB relative digital drive by changing the FLAC peak. Spectra are aligned at 1 kHz. The quieter-minus-louder divergence is the compression score curve. Regions where that score rises are treated as compression; deep notches that do not move with level are treated as fixed nulls. Those regions enter the fitter as boost-blocked bands (cuts may still land there). The response graph overlays the score as a teal filled map, hatches compression bands, and marks fixed nulls in a separate colour from refine EQ-immune nulls. This is a safety and honesty policy for peaking EQ, not a near-field cabinet measurement and not mixed-phase FIR.

Measurement does not write Music Assistant DSP by default. It plays the sweep, records, and writes an APO file for manual import. An optional toggle temporarily disables the player DSP chain for the first sweep and restores it afterwards, so the sweep is the room and the loudspeaker alone. Leave that toggle off when the DSP API is unavailable or when EQ is already cleared on the player.

After a successful fit, Measure can write the chosen deliverable to the player. That needs a Music Assistant login with `config.players.write` (builtin admins hold `*`). The Apply to player button stays disabled without that scope. An optional “Apply EQ to the player after measure” switch runs the same write automatically when the login allows it.

**Parametric EQ.** Replaces the first `parametric_eq` filter (or appends one), enables the DSP chain, disables every `convolution` filter, and leaves other filters in place.

**Convolution IR.** Designs a minimum-phase FIR from the calibrated spectrum (and L/R spectra when stereo measure is on) toward the selected target, with the same boost ceiling and multi-level `noBoost` regions as the peaking fitter. An optional bass-boost taper (default on, floor 40 Hz) zeroes positive boost below the floor and ramps quadratically to full by `max(floor+60, 100)` Hz; cuts are unchanged. The same taper applies to parametric EQ. The FIR length is an 8192-point FFT at the measurement sample rate (typically 48 kHz). Music Assistant resamples the IR to each stream rate, so one file covers 44.1–192 kHz content. Export is a mono or stereo 16-bit WAV; time-domain peaks above unity are scaled so PCM does not clip. Apply uploads it with `config/dsp_irs/upload`, then writes a `convolution` filter (`ir_id`, `gain`) via `config/players/dsp/save`, and disables every `parametric_eq` on that player. Refine stays parametric-only.

**Generate room EQ from one capture.** After a successful measure the averaged spectra (and L/R when stereo) stay in memory. In Output, change deliverable, target, bands, max boost, or bass taper, then Generate room EQ — no new sweep. A previously exported capture zip can be imported under Capture to restore that session for the same path; the zip is rewritten when channel artefacts are present. Multi-level `noBoost` regions are kept from the live measure; an imported zip that predates that data rebuilds without those guardrails.

**Full capture export.** An optional Measure toggle retains the windowed Farina IR, the raw 0 dB microphone recording, measured/target/predicted spectra (including per-channel spectra when stereo), and the correction WAV when Convolution is selected. After the fit it builds a zip for offline diagnosis and later import. Multi-position sessions keep the last seat’s time-domain captures; the shared spectrum in the zip is the averaged fit input.

## Review

After the preset is applied or imported and the parametric EQ is enabled on the player, Review plays the same sweep with DSP left as the user set it. The app does not read the DSP config for the comparison. The new spectrum is not fitted again. The app reports the mean and peak absolute difference from the target inside the fit band, and the difference from the predicted curve after removing the level offset at 1 kHz. The preamp is a level change, so it is not counted as tonal error.

## Target curves

The fitter and the review use the same relative target. Each curve is 0 dB at 1 kHz. None of them is an absolute sound-pressure calibration, and the microphone sensitivity figure is still not applied.

A bass shelf is 0 dB at its corner and reaches its full gain one octave below that corner. A treble shelf is 0 dB at its corner and reaches its full gain one octave above. Gain follows log frequency between those points. These three curves set the broadband tilt to 0 dB per octave, so the band between the shelves stays at 0 dB. The ramps approximate the shelf filters cited below.

| Target | Bass shelf | Treble shelf | Approximation |
| --- | --- | --- | --- |
| Flat | none | none | The normalised measurement. |
| Harman | +6.6 dB, corner 105 Hz | -2.4 dB, corner 2.5 kHz | Olive, Welti, and McMullin, AES convention paper 8994 (2013). Listeners preferred an in-room loudspeaker response of about +6.6 dB below 105 Hz and -2.4 dB above 2.5 kHz. |
| B&K 5128 | +6.4 dB, corner 125 Hz | -1.4 dB, corner 2.5 kHz | Olive, AES convention paper 10193 (2024). DFMod adds a +6.4 dB shelf at 125 Hz and a -1.4 dB shelf at 2.5 kHz to the B&K Type 5128 diffuse-field response. The diffuse-field ear-canal shape is omitted: this measurement is a free-field microphone, so that ear gain is not part of the loudspeaker target. The shelves are the preference offset, and they are smooth enough for the peaking fit. |

An older install that had enabled the +3 dB bass shelf, and has not yet stored a named target, opens on Harman.

## Iterative refine

The first measurement is the unprocessed sweep. The fitter writes a parametric preset, and the app remembers that preset for the player. Later passes do not import it into Music Assistant.

Each refine pass filters the sweep samples with the current bands and preamp, then serves that FLAC on the phone HTTP path. Deconvolution still uses the inverse of the unprocessed sweep, so the spectrum is the room and the loudspeaker with that equaliser in the stimulus. Refine requires the phone HTTP sweep source. Player DSP is left as the user set it, including the optional bypass.

The comparison uses the first-pass spectrum as the baseline. The prediction is that spectrum plus the magnitude of the current bands and preamp. Both the prediction and the new measurement are level-aligned at 1 kHz before the difference is taken. A bin is unresponsive when the filters predicted at least 2.5 dB of movement toward the target and the measurement moved by less than 15% of that prediction. Adjacent bins are grouped. A group is an EQ-immune null only when it is at least one-sixth of an octave and narrower than one octave, or when it is a deep notch (8 dB or more below the target, still within 2 dB of that depth) that is still that narrow. A two-octave bass hole on a small loudspeaker is remaining error, not a null. The fitter does not add a band in a kept null, does not raise the gain of a band whose centre lies in one, and does not add a boost within one-sixth of an octave of one.

The exported preset is the full chain for Import APO/REW Preset, with no `Channel:` line. The user imports it once, when the loop has stopped or when they choose to keep the current chain.

The loop stops when the incremental fit adds no useful band, or when the only remaining error sits in EQ-immune nulls. The remembered record is per player in private preferences. Absolute SPL is still out of scope.

## APO preset

The export matches the text Music Assistant writes from Parametric EQ → Export APO Preset, which Import APO/REW Preset reads back. The mono form has no `Channel:` line, so the import applies to all channels and replaces the bands already in the equaliser. A stereo measure writes `Channel: L` and `Channel: R` blocks before each channel’s preamp and filters.

```
Preamp: -2.40 dB
Filter 1: ON PK Fc 86.4 Hz Gain -4.50 dB Q 2.000
Filter 2: ON PK Fc 250.0 Hz Gain -2.10 dB Q 1.400
```

Frequency is one decimal place. Gain and the preamp are two. Q is three. The type is `PK`. The bandwidth form is not used, because the importer reads the Q field. The file is UTF-8 without a byte-order mark, and each line ends with a line feed.

In Music Assistant, open the player, then DSP, then Parametric EQ, and choose Import APO/REW Preset. The import replaces the bands on all channels. Music Assistant applies the preamp when it is non-zero, and leaves an existing preamp in place when the line is `0.00 dB`. A preset with no filter lines clears the bands.

## Microphone

The intended USB microphone is the Dayton Audio iMM-6C. The UMM-6, the analogue iMM-6, and the miniDSP UMIK-1 and UMIK-2 use the same kind of calibration file. Android lists a USB microphone as an input of type USB device or USB headset, and the product string is often a generic audio-codec name. The app selects a model from that string only when the string contains the model name, which the UMIK models often publish and the Dayton USB models usually do not. Otherwise it asks for the model. The choice is stored for that product string.

Setup lists every USB microphone, every wired headset, and at most one built-in microphone. Telephony and other internal Android routes are omitted. Recording prefers the unprocessed source, and tries a stereo capture when the microphone does not offer mono. The iMM-6C presents one capsule on both channels, so a stereo capture is averaged.

Choosing a named microphone does not apply a family-average curve. Dayton and miniDSP issue a calibration file per serial. Those files are manufacturer copyright and are not redistributed with the app. Setup can optionally download a file when the operator taps Download factory calibration: Dayton’s iMM-6 lookup for the iMM-6 and iMM-6C (`support.daytonaudio.com`), Dayton’s UMM-6 lookup, and miniDSP’s UMIK 0-degree lookup (`www.minidsp.com`). The 0-degree UMIK file is the capsule pointed at the loudspeaker. The 90-degree file is not used. A successful download (or an imported `.txt`) is stored in app-private offline storage keyed by model and serial, and can be exported to user storage. Re-entering the serial reloads the offline copy without contacting the manufacturer. “Other calibrated microphone” still needs a file.

The calibration file is frequency, the microphone’s error in decibels, and an optional phase. The error is subtracted, which is how Room EQ Wizard treats the file. An iMM-6C file often begins with `*1000Hz` and a sensitivity figure. That line is stored for display and is not applied. Room EQ Wizard does not treat it as an SPL calibration for this microphone, and Android does not expose the gain law it uses for the UMM-6 either. Phase is ignored.

## Music Assistant

The Setup tab lists Music Assistant servers found on the local network. When several addresses are advertised, the app prefers an IPv4 on the same subnet as the phone. TLS is used when the entered address starts with `https://` or `wss://`. A bare address stays cleartext and is not rewritten to TLS. The first message is the server info. Authentication is either `auth` with a long-lived token from Settings → Profile, or `auth/login` with username and password followed by `auth` with the returned session token. Server, player, and microphone details live on the Setup tab; the Measure tab keeps playback controls and the response graph.

| Action | Command |
| --- | --- |
| List players | `players/all` |
| Play the sweep | `player_queues/play_media` |
| Stop | `players/cmd/stop` |
| Volume | `players/cmd/volume_set` |
| Power | `players/cmd/power` |
| Read DSP | `config/players/dsp/get` (`config.players.read`) |
| Write DSP | `config/players/dsp/save` (`config.players.write`) |
| Current user | `auth/me` |
| Roles and scopes | `auth/roles` |

The phone HTTP source needs the player host to be able to open a TCP connection to the phone. The Music Assistant file source does not. A Wi-Fi roam that changes the phone’s address drops the WebSocket. The next command opens it again, authenticates, and retries once. During a measurement the phone holds a Wi-Fi lock so the radio stays up. On the phone HTTP source that keeps the sweep download reachable. The session or long-lived token is encrypted with a key that stays in the Android Keystore. The account password is not stored. The username is kept in private preferences. A plaintext token from an older install is removed after the first successful connect.

## Limits

Music Assistant may re-encode the FLAC, and the player may resample it. A constant delay does not move the frequency response. A process that changes the sweep, including a loudness control left on at the player, does. Absolute SPL and mixed-phase FIR are not part of this version. Convolution export is minimum-phase only. The window includes the room. It is not an anechoic loudspeaker measurement. Per-channel Music Assistant DSP depends on the player; many endpoints share one parametric EQ. Stereo convolution uses a two-channel IR (L→L, R→R), which Music Assistant accepts; true four-channel IRs are rejected by the server.

## Sweep source

Setup selects one of three sweep sources. The value is stored in the `roomeq` preferences under `sweep_source`. The default is `PhoneHttp`. The Music Assistant file URI is stored as `mass_sweep_uri`.

| Source | Stored value | What plays |
| --- | --- | --- |
| This phone (HTTP) | `PhoneHttp` | Stereo FLAC from the phone's HTTP server. Music Assistant plays that URL. Sample rate follows the microphone, preferring 48 kHz. |
| Music Assistant file | `MassFile` | A filesystem or library URI Music Assistant already indexes. The phone generates a 48 kHz stimulus for analysis only and does not start `SweepHttpServer`. |
| Sendspin | `Sendspin` | A Sendspin client uplink to Music Assistant. The phone is not a Sendspin server. See below. |

### Music Assistant-hosted file

Place a stereo 48 kHz FLAC or WAV of the same sweep under a Local Files or SMB folder that Music Assistant indexes. Paste the URI Music Assistant uses, for example `filesystem_local://RoomEQ/sweep_48k.flac`.

When that source is selected, the phone generates the 12 second stimulus at 48 kHz and uses it only to analyse the recording. Recording starts, then `player_queues/play_media` receives the stored URI. A blank URI is rejected before playback. Music Assistant does not open a TCP connection to the phone to fetch the sweep.

The file must be that generated sweep: 12 seconds, 20 Hz to 20 kHz, 48 kHz, both channels identical, peak −3 dBFS. A different file makes the deconvolution wrong.

### Sendspin client uplink

Sendspin 1.0 `source@v1` is a client role. The phone connects to Music Assistant and sends the sweep upstream. Music Assistant plays that live input on the chosen player. The phone does not run a Sendspin server, and it does not advertise `player@v1`.

On a cleartext LAN the phone dials the native Sendspin port `ws://<host>:8927/sendspin` with no Music Assistant auth frame. That makes the client a normal Sendspin peer visible under Players in every Music Assistant UI. The authenticated webserver route on the API port (`/sendspin` with a first-frame token) binds the client to API sessions that use the same token, so the browser UI would not list it; the app only falls back to that route when the native port is unreachable, or when the control connection is TLS. After the socket is up, the client sends `client/init` (version 1, suite `25519_ChaChaPoly_SHA256`) and completes `Noise_KKpsk2_25519_ChaChaPoly_SHA256`. The Noise PSK is the stored long-term PSK for that `server_id` when one exists, otherwise the device pairing PSK or the Sentinel PSK. Later JSON and PCM travel as Noise transport ciphertexts.

After the handshake:

1. `client/hello` lists only `source@v1`. `unpaired_access.enabled` is false (sendspin-kmp default): Music Assistant holds the device until the Pairing PSK flow finishes, and only then activates the source. The pair method offered is `pairing_psk` with an empty descriptor. Setup shows the version-0 pairing token (`SP:0` plus base32 of the client public key and pairing PSK), matching music-assistant/sendspin-kmp `PairingToken.mint`.
2. Music Assistant must activate a `source@…` role after pairing. By default the app drives `config/players/setup` and `config/flows/submit` on the authenticated API session (pairing token form) so the operator does not leave MA-REQ. That path is for external Sendspin clients; the mobile app's built-in web player uses `sendspin/pair_web_player` instead. Setup can disable automatic pairing; the token remains for a manual Music Assistant setup. Measure waits up to 120 seconds for the source activate before opening the microphone. Without a source role no audio is sent.
3. On a pairing activate with method `pairing_psk` and a pairing-PSK handshake, the client sends `client/pair-init` then `client/pair-finalize` with a fresh long-term PSK. After `server/pair-finalize` the phone stores that PSK with the `server_id`. The server re-handshakes in band to the long-term PSK (prologue is the previous handshake hash).
4. One `client/time` / `server/time` sample sets the clock offset. Drift stays 0, which matches `compute_server_time` while the filter is not yet applying drift. A full eight-message burst is not collected. The spec forbids the server from closing solely because a burst is short.
5. `client/state` reports `available: true`, `signal: present`, and the same display name as `client/hello` (`MA-REQ` or `MA-REQ (<model>)`). That name is the Players entry and the Live Input. `set_name` is not offered.
6. `player_queues/play_media` is called with `<sendspin-instance-id>://audio_source/<client-id>` on the selected player, unless Setup overrides that with a manual live-input URI. That default URI is `create_uri(MediaType.AUDIO_SOURCE, instance_id, client_id)`. `play_media` selects the URI on the player; it does not enqueue it. The instance id comes from `config/providers`, preferring an id of `sendspin` when several Sendspin providers are enabled.
7. On `server/command` with `source.command` `start`, the client sends `client-stream/start` (`codec` `pcm`, `channels` 2, `sample_rate` 16000, 44100, or 48000, `bit_depth` 16, no `codec_header`) and then encrypted source-audio chunks.
8. Each chunk plaintext is type byte 12, an 8-byte big-endian server-clock timestamp in microseconds, then little-endian signed 16-bit stereo PCM. Both channels carry the sweep, peaked at −3 dBFS, in 20 ms pieces. The timestamp is the synthetic capture time of the first sample in the chunk. After the sweep the client sends `client-stream/end` for `source`. The server’s silence-hold covers the recording tail.

The phone stores an X25519 private key (the Sendspin `client_id` is its public key), a 32-byte pairing PSK, and long-term pairing records keyed by `server_id`. A missing or invalid identity regenerates the keys; Music Assistant then treats the phone as a new client.

The Noise handshake and any pairing wait run before the microphone opens. The recording lead stays 8 seconds. That window is the time for `play_media` and the server’s `start`, and the wait for `start` is 7 seconds so it falls inside the lead.

In-app iterative refine equalises the phone HTTP FLAC stimulus only. Refine with Sendspin or a Music Assistant file URI is rejected before playback.

## Modules

`measure` is a JVM library: the sweep, the FFT convolution, the calibration parser, the spectrum, the fitter, the FLAC encoder, the HTTP server, and the APO preset. `app` is the Android client.
