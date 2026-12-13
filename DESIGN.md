# Room EQ

The app measures a loudspeaker and the room together. Music Assistant plays a sweep on the chosen player. The phone records it with a calibrated microphone. The result is an Equalizer APO preset for that player’s parametric EQ. A second sweep, taken with that EQ enabled, reports the deviation that remains.

## Signal path

1. The phone generates a 12 second exponential sine sweep from 20 Hz to 20 kHz and encodes a stereo 16-bit FLAC peaking at −3 dBFS. Both channels carry the same sweep, so the pair is measured as one source. FLAC is lossless; Farina deconvolution still sees sample-accurate PCM after Music Assistant decodes the file.
2. The phone serves that FLAC at `http://<phone>:<port>/sweep/<id>.flac` with `Content-Type: audio/flac`. The server listens on every interface and answers several downloads at once, because Music Assistant fetches the file more than once before it will play. The path is a fresh identifier for each measurement. The address in the URL is the phone's LAN address at the moment measurement starts.
3. The app calls `player_queues/play_media` with that URL and `option` `replace`. The queue id is the player id.
4. Recording starts before playback. The capture is the sweep length, plus 8 seconds for Music Assistant to start, plus 3 seconds of decay.
5. Convolution with the Farina inverse sweep produces the impulse response. The impulse peak absorbs the delay of Music Assistant, the player, and the room.
6. A window from 2 ms before the peak to 500 ms after it is transformed, smoothed at one-sixth octave, and corrected by the microphone calibration. The curve is normalised to 0 dB at 1 kHz.
7. A fitter places up to eight peaking bands. The preamp is the negative of any net boost, so the chain does not raise the peak level.

Measurement does not read or write Music Assistant DSP by default. It plays the sweep, records, and writes an APO file for manual import. An optional toggle temporarily disables the player DSP chain for the first sweep and restores it afterwards, so the sweep is the room and the loudspeaker alone. Leave that toggle off when the DSP API is unavailable or when EQ is already cleared on the player.

## Review

After the preset is imported and the parametric EQ is enabled on the player, Review plays the same sweep with DSP left as the user set it. The app does not read the DSP config. The new spectrum is not fitted again. The app reports the mean and peak absolute difference from the target inside the fit band, and the difference from the predicted curve after removing the level offset at 1 kHz. The preamp is a level change, so it is not counted as tonal error.

## Iterative refine

The first measurement is the unprocessed sweep. The fitter writes a parametric preset, and the app remembers that preset for the player. Later passes do not import it into Music Assistant.

Each refine pass filters the sweep samples with the current bands and preamp, then serves that FLAC on the same path as the first pass. Deconvolution still uses the inverse of the unprocessed sweep, so the spectrum is the room and the loudspeaker with that equaliser in the stimulus. Player DSP is left as the user set it, including the optional bypass. The app does not write parametric EQ between passes.

The comparison uses the first-pass spectrum as the baseline. The prediction is that spectrum plus the magnitude of the current bands and preamp. Both the prediction and the new measurement are level-aligned at 1 kHz before the difference is taken, so the preamp and the spectrum normalisation are not treated as a miss. A bin is unresponsive when the filters predicted at least 1.5 dB of movement toward the target and the measurement moved by less than 35% of that prediction. Adjacent bins are grouped. A group is kept when it spans at least one-sixth of an octave, or when it contains a notch 8 dB or more below the target that is still within 2 dB of that depth. Those ranges are EQ-immune nulls. The fitter does not add a band there, does not raise the gain of a band whose centre lies in one, and does not add a boost within one-sixth of an octave of one. Filter energy that spills into a null is penalised, so a wide cut or boost is not used to dig around the hole.

The exported preset is the full chain: kept bands, any gain changes, new bands, and a recomputed preamp. It is the text Import APO/REW Preset already accepts, with no `Channel:` line. The user imports it once, when the loop has stopped or when they choose to keep the current chain. Another refine pass plays that chain on the sweep in the app. It does not require the previous chain to be loaded on the player.

The loop stops when the incremental fit adds no band and no gain change that clears the existing stop threshold and the 0.4 dB minimum gain, or when the only remaining error above that threshold sits in EQ-immune nulls. The remembered preset is the last chain that was kept. The Measure tab reports the mean and peak absolute error inside the fit band with those nulls left out. When the nulls are the limit, the status is that further EQ will not improve them and they are a room or loudspeaker limit.

The remembered record is per player, in private preferences: the APO text, the time, the target curve, the band count, the preamp, the first-pass spectrum, the current prediction, the immune ranges, and whether the loop has stopped. A new measurement replaces it. Absolute SPL is still out of scope. If the filtered sweep would exceed full scale it is attenuated just enough to avoid clipping. That guard is broadband. A preamp that only makes the sweep quieter is kept in the file, and the 1 kHz normalisation still removes level from the curve.

## APO preset

The export matches the text Music Assistant writes from Parametric EQ → Export APO Preset, which Import APO/REW Preset reads back. There is no `Channel:` line, so the import applies to all channels and replaces the bands already in the equaliser.

```
Preamp: -2.40 dB
Filter 1: ON PK Fc 86.4 Hz Gain -4.50 dB Q 2.000
Filter 2: ON PK Fc 250.0 Hz Gain -2.10 dB Q 1.400
```

Frequency is one decimal place. Gain and the preamp are two. Q is three. The type is `PK`. The bandwidth form is not used, because the importer reads the Q field. The file is UTF-8 without a byte-order mark, and each line ends with a line feed.

In Music Assistant, open the player, then DSP, then Parametric EQ, and choose Import APO/REW Preset. The import replaces the bands on all channels. Music Assistant applies the preamp when it is non-zero, and leaves an existing preamp in place when the line is `0.00 dB`. A preset with no filter lines clears the bands.

## Microphone

The intended USB microphone is the Dayton Audio iMM-6C. The UMM-6, the analogue iMM-6, and the miniDSP UMIK-1 and UMIK-2 use the same kind of calibration file. Android lists a USB microphone as an input of type USB device or USB headset, and the product string is often a generic audio-codec name. The app selects a model from that string only when the string contains the model name, which the UMIK models often publish and the Dayton USB models usually do not. Otherwise it asks for the model. The choice is stored for that product string.

Recording prefers the unprocessed source, and tries a stereo capture when the microphone does not offer mono. The iMM-6C presents one capsule on both channels, so a stereo capture is averaged.

The calibration file is frequency, the microphone’s error in decibels, and an optional phase. The error is subtracted, which is how Room EQ Wizard treats the file. An iMM-6C file often begins with `*1000Hz` and a sensitivity figure. That line is stored for display and is not applied. Room EQ Wizard does not treat it as an SPL calibration for this microphone, and Android does not expose the gain law it uses for the UMM-6 either. Phase is ignored. For a UMIK-1 pointed at the loudspeaker, import the 90-degree file.

## Music Assistant

The Setup tab browses mDNS for `_mass._tcp` and lists matching Music Assistant servers. Connect to `ws://<host>:8095/ws`, or `wss://` when the host is entered as `https://` or `wss://`. A bare address is not rewritten to TLS, and an https address is not rewritten to cleartext. The first message is the server info. Authentication is either `auth` with a long-lived token from Settings → Profile, or `auth/login` with username and password followed by `auth` with the returned session token. Server, player, and microphone details live on the Setup tab; the Measure tab keeps playback controls and the response graph.

| Action | Command |
| --- | --- |
| List players | `players/all` |
| Play the sweep | `player_queues/play_media` |
| Stop | `players/cmd/stop` |
| Volume | `players/cmd/volume_set` |
| Power | `players/cmd/power` |
| Read DSP | `config/players/dsp/get` |
| Write DSP | `config/players/dsp/save` |

The phone and the Music Assistant host must be on a LAN that allows the host to open a TCP connection to the phone. A Wi-Fi roam that changes the phone's address drops the WebSocket. The next command opens it again, authenticates, and retries once. During a measurement the phone holds a Wi-Fi lock so the radio stays up while Music Assistant downloads the sweep. The session or long-lived token is encrypted with a key that stays in the Android Keystore. The account password is not stored. The username is kept in private preferences. A plaintext token from an older install is removed after the first successful connect.

## Limits

Music Assistant may re-encode the FLAC, and the player may resample it. A constant delay does not move the frequency response. A process that changes the sweep, including a loudness control left on at the player, does. Separate left and right sweeps, absolute SPL, and writing the DSP config from the phone are not part of this version. The window includes the room. It is not an anechoic loudspeaker measurement.

## Later: other sweep sources

HTTP FLAC from the phone is the only sweep delivery path in this version. Two further sources are deferred:

1. **Music Assistant-hosted file.** A pre-placed FLAC (or WAV) under a Local Files or SMB folder, played by URI, so Music Assistant never opens a TCP connection back to the phone.
2. **Sendspin client uplink.** Sendspin 1.0 allows a paired **client** to send audio *to* the Music Assistant server (`source@v1` / live input / “audio input”) as well as receive audio from it. The phone stays a Sendspin client. It does not run a Sendspin server. The sweep would flow phone → Music Assistant → the chosen player. That path avoids inbound HTTP to the phone after a Wi-Fi roam.

EQ targets beyond flat (Harman and B&K 5128 preference curves) are also deferred.

## Modules

`measure` is a JVM library: the sweep, the FFT convolution, the calibration parser, the spectrum, the fitter, the FLAC encoder, the HTTP server, and the APO preset. `app` is the Android client.
