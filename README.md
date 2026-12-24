# Turnip for Android

**Auto-editor for tricking practice videos.** Take a raw recording of a
tricking session on your phone, and Turnip trims out the setup and wait
time, splits multi-trick recordings into one clip per trick, and
auto-crops each clip to the athlete.

Named for **turn + snip** — the two things it does.

This is the Android app. It does what
[`turnip-ios`](https://github.com/hoiekim/turnip-ios) does — the same
screens, the same detection pipeline, the same tests — built with Kotlin and
Jetpack Compose. Where the two platforms differ (camera, media library,
sign-in), [`docs/PORTING.md`](docs/PORTING.md) says how.

## Run it

You need a computer with **[Android Studio](https://developer.android.com/studio)**
and an Android phone (Android 10 or later) with a USB cable — or the emulator
Android Studio comes with.

1. Clone this repository and open its folder in Android Studio
   (**File → Open**). Let it finish syncing; the first sync downloads the
   Android SDK pieces and libraries the build needs.
2. On the phone, turn on **Developer options → USB debugging**
   ([how](https://developer.android.com/studio/debug/dev-options)), plug it
   in, and accept the prompt on the phone. (Or skip this and pick an emulator
   in the device menu.)
3. Press **Run ▶**.

That's all. The first build also downloads the RTMPose-t pose models and
calibration table (about 9 MB total, checksum-verified from `turnip-ml`
`pose-models-v1`) into `app/src/main/assets/models/`, so it needs an internet
connection once. If that download fails (the build warns and carries on, but
pose analysis won't work), fetch the files by hand and build again:

```bash
BASE_URL="https://github.com/hoiekim/turnip-ml/releases/download/pose-models-v1"
mkdir -p app/src/main/assets/models
curl -fL -o app/src/main/assets/models/rtmdet_nano_person_fp16.tflite "$BASE_URL/rtmdet_nano_person_fp16.tflite"
curl -fL -o app/src/main/assets/models/rtmpose_t_256x192_fp16.tflite "$BASE_URL/rtmpose_t_256x192_fp16.tflite"
curl -fL -o app/src/main/assets/models/calibration_rtmpose_t.json "$BASE_URL/calibration_rtmpose_t.json"
```

**From a terminal instead**, with the Android SDK installed (Android Studio
installs it) and a phone or emulator connected:

```bash
./gradlew installDebug
```

then open **Turnip** on the phone. On Windows, use `gradlew.bat installDebug`.
If Gradle cannot find the SDK, create `local.properties` with
`sdk.dir=/path/to/Android/sdk` (Android Studio writes it for you).

A real phone is the better test: the camera needs one, and pose analysis
runs much faster on a phone's CPU than on an emulated one.

## What it does

You film a tricking session. Turnip:

1. **Detects each trick** — finds the contiguous spans of athletic
   motion inside your recording.
2. **Trims each window** — 1 second of lead-in before the motion and 3
   seconds after it, so the landing stays in, with no walk-to-the-spot /
   wait-for-your-turn dead time.
3. **Auto-crops** — bounding box of the athlete across the trick,
   expanded to a target aspect ratio (9:16 for Reels/Shorts by default).
4. **Exports** — one clip per trick, straight to your gallery.
   Tap-preview / tap-reject / drag-adjust each in the preview UI before
   export.

All on-device. No server, no data upload for the core auto-edit path.

## Privacy

Turnip never sends your videos anywhere. There are no uploads and no
analytics in the auto-edit path. The Profile — your saved clips' trick
names, levels and reps — is computed and kept on your phone only.
Contribution, built but not yet released, adds an opt-in Sign in with Google
account that sends a named clip's pose keypoints and trick names to
`turnip-farm`, only once you have agreed on its confirmation sheet. The app
asks for access to your videos to show them, save the clips you export and
delete a saved clip's video when you ask it to, and for camera and
microphone access to record takes in the app. See the
[privacy policy](https://turnip.hoie.kim/privacy/android)
(source: [`site/privacy.html`](site/privacy.html)) and the technical notes in
[`docs/PRIVACY.md`](docs/PRIVACY.md).

## Status

The v1 flow is the iOS app's: Home (a grid of every video in your gallery)
opens `Processing` when you tap a video; `Processing` runs the detection
pipeline and opens Clip List, a grid of the detected clips; a tile opens
Name Clips on that clip, where a tap opens the clip editor, clips can be
discarded or added, and each gets its trick names. "Save Clips" saves the
clips to your gallery and to the on-device clip library the Profile — the
page before Home, a swipe away — is built from. The camera runs pose
inference on its live frames while a take is recording, so a take it covered
end to end lands on Clip List straight from Stop.

`ModelUpdates` checks for an over-the-air trick-detection model on launch
and foreground. The model the farm publishes is a Core ML package; this app
runs that same file with a small interpreter of its own
(`trickmodel/MLProgram.kt`), so both apps load one artifact.

Contribution needs two things this repository cannot supply: a Google OAuth
client ID (`-Pturnip.googleServerClientId=…`, see
[`CONTRIBUTING.md`](CONTRIBUTING.md)) and the same ID set as `turnip-farm`'s
`GOOGLE_CLIENT_ID`, without which its `POST /api/auth/google` is off. Until both
exist, the contribution switch explains that sign-in is unavailable.

See [`docs/DESIGN.md`](docs/DESIGN.md) for the architecture and
[`CONTRIBUTING.md`](CONTRIBUTING.md) for development setup and tests.
Every push to `main` ships to Google Play's internal testing track;
[`docs/RELEASING.md`](docs/RELEASING.md) has the pipeline and its one-time
setup.

## Requirements

- Android 10 (API 29) or later, on any phone. Pose inference runs on the CPU
  through LiteRT (TensorFlow Lite), so every device and the emulator run the
  same code path.
- To build: a current Android Studio (the build uses Android Gradle Plugin
  9.5 and compiles against Android 17 / API 37), or JDK 17+ and the Android
  SDK for the command line. The Gradle wrapper fetches the right Gradle.

## Contributing

Contributions welcome. Standard flow:

1. Fork the repo
2. Branch from `main`
3. Open a PR against `hoiekim/turnip-android`

See [`CONTRIBUTING.md`](CONTRIBUTING.md) for dev setup, tests, and PR
conventions.

## License

[Apache 2.0](LICENSE).

## Sibling repos

- [`turnip-ios`](https://github.com/hoiekim/turnip-ios) — the iOS app, and
  the home of the shared design documents
- `turnip-farm` — backend service (pose-sequence and label ingest,
  moderation, dataset export; never video)
- `turnip-ml` — Python training pipeline (trains the trick-detection
  model on contributed pose sequences and labels, and publishes it as
  an OTA model)
