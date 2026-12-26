# Contributing to Turnip for Android

Thanks for your interest in contributing. This app is the Android port of
[`turnip-ios`](https://github.com/hoiekim/turnip-ios) — see the
[README](README.md) for current status, [`docs/DESIGN.md`](docs/DESIGN.md)
for the architecture, and [`docs/PORTING.md`](docs/PORTING.md) for how the
port maps the iOS app onto Android.

## Development environment

- **Android Studio**, a current release — the build uses Android Gradle
  Plugin 9.5 and Kotlin 2.5, and compiles against API 37. Or, for the command
  line only: **JDK 17 or later** and the **Android SDK** (`ANDROID_HOME`, or
  `sdk.dir` in `local.properties`). The Gradle wrapper (`./gradlew`) fetches
  the pinned Gradle itself.
- **Android 10 (API 29)** minimum; targets API 36.
- No particular device. Pose inference runs on the CPU through LiteRT, so the
  emulator and any phone run the same code path; a phone is needed for the
  camera and is much faster at pose analysis.

Setup:

1. Open the repository in Android Studio, or run `./gradlew assembleDebug`.
2. The first build downloads the RTMPose-t pose models and calibration table
   (`pose-models-v1`) into `app/src/main/assets/models/` (`downloadPoseModel`,
   wired before `preBuild`; checksum-verified; not committed). Building offline
   or with `-Pturnip.skipModelDownload=true` skips them: the app still builds
   and runs, but nothing pose-related does — live pose on the camera and
   Processing's analysis both need them.
3. `./gradlew installDebug` with a device or emulator connected.

### Build properties

Set these in `~/.gradle/gradle.properties` or pass them with `-P`; none is
needed for a working debug build.

| property | default | what it is |
| --- | --- | --- |
| `turnip.farmEndpoint` | `https://turnip.hoie.kim` | the `turnip-farm` base URL contribution talks to |
| `turnip.modelUpdateEndpoint` | `https://turnip.hoie.kim` | where `ModelUpdates` checks for an OTA trick model |
| `turnip.googleServerClientId` | empty | the Google OAuth **web** client ID the farm verifies ID tokens against; empty leaves Sign in with Google unavailable |
| `turnip.skipModelDownload` | `false` | skip downloading the pose models |

Contribution's sign-in posts the Google ID token to `POST /api/auth/google`
on the farm. The farm answers `404` there until its `GOOGLE_CLIENT_ID` is set
to the same web client ID.

## Dependency updates

Library and plugin versions live in one place,
[`gradle/libs.versions.toml`](gradle/libs.versions.toml); the Gradle version
in `gradle/wrapper/gradle-wrapper.properties`.

| pin | where | updater |
| --- | --- | --- |
| GitHub Actions commit SHAs | `.github/workflows/` | Dependabot (`github-actions`, weekly) |
| Libraries, plugins, Gradle | `gradle/libs.versions.toml`, wrapper properties | Dependabot (`gradle`, weekly) |
| gitleaks and its archive checksums | `ci_scripts/install-gitleaks.sh` | by hand, below |
| The RTMPose-t models (`pose-models-v1`) and checksums | `app/build.gradle.kts` (`downloadPoseModel`) | by hand |

Every bump arrives as an ordinary reviewable PR; nothing automerges.

### Bumping gitleaks

`VERSION` and the `SHA256_*` values in `ci_scripts/install-gitleaks.sh` are
the only copies CI reads. gitleaks publishes one archive per platform and a
checksums file beside them:

```bash
curl -fsSL https://github.com/gitleaks/gitleaks/releases/download/v<version>/gitleaks_<version>_checksums.txt
```

A new version can recognise patterns the old one did not, so run
`ci_scripts/scan-secrets.sh` over the working tree with the new binary before
pushing the bump.

## Branching workflow

1. Fork the repo
2. Branch from `main` (`git checkout -b your-feature-name`)
3. Make your changes, with focused commits
4. Open a PR against `hoiekim/turnip-android` `main`

## Pull request conventions

- Fill out the PR template — summary, screenshots (for UI changes), test
  plan, and linked issues
- Keep PRs scoped to one change
- Reference the issue a PR closes with `Closes #N` in the description
- A change to product behaviour belongs in both apps. If it lands here first,
  say so in the PR, and open the matching `turnip-ios` issue

## Review process

- At least one reviewer approval is required before merge
- CI must pass before merge — describe how you tested your change in the
  PR's test plan regardless, since CI does not run device tests

## Testing guidance

The tests mirror `turnip-ios`'s: each XCTest class is a JUnit class of the
same name with the same test methods.

- **Unit tests** (`app/src/test`) run on the JVM, with no Android runtime.
  Code that touches the platform sits behind an interface the tests fake.
  New logic ships with unit tests.

  ```bash
  ./gradlew testDebugUnitTest
  ```

- **Device tests** (`app/src/androidTest`) need a phone or emulator: the UI
  tests (`ScreenshotTests`, `FollowModeTests`,
  `ExpansionTransitionVerificationTests`) and the tests that decode real
  video, run the pose model, or use the encoder.

  ```bash
  ./gradlew connectedDebugAndroidTest
  ```

  CI compiles them on every PR (`compileDebugAndroidTestKotlin`) but does not
  run them, as `turnip-ios`'s CI does not run its UI tests. A PR that changes
  code only they cover owes a device run in its test plan.

  The UI tests (`app/src/androidTest/.../uitests/`) launch the app into the
  debug build's screenshot harnesses, the same `-screenshot…` flags as
  `turnip-ios`. Run one class with
  `-Pandroid.testInstrumentationRunnerArguments.class=com.hoiekim.turnip.uitests.ScreenshotTests`.
  On an emulator, use 3-button navigation and the on-screen keyboard (hardware
  keyboard off). Screenshots land in the app's external files directory under
  `screenshots/`, and each path is logged as `TURNIP_SCREENSHOT:` (tag
  `TurnipUITests`). To open a harness by hand on a debug build:

  ```bash
  adb shell am start -n com.hoiekim.turnip/.app.MainActivity --esa args -screenshotClipList
  ```

### Detection evaluation

Unit tests pin the detector's rules on synthetic poses; whether those rules
find tricks in real footage is a separate question.
`TrickDetectionEvaluationTests` answers it: it runs the whole pipeline on
hand-labelled videos and scores the clips. Change a detection threshold
against it, not by feel.

The footage is recordings of real people, so it never goes in this
repository (`.gitignore` excludes `turnip-eval/`). Push it to the device and
name the directory on the run; without it the test skips:

```bash
adb push ~/turnip-eval /sdcard/Android/data/com.hoiekim.turnip/files/turnip-eval
./gradlew connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.hoiekim.turnip.processing.TrickDetectionEvaluationTests \
  -Pandroid.testInstrumentationRunnerArguments.TURNIP_EVAL_DIR=/sdcard/Android/data/com.hoiekim.turnip/files/turnip-eval \
  -Pandroid.testInstrumentationRunnerArguments.TURNIP_EVAL_LABEL=my-change
```

Each run writes its scored clips to `<dir>/results/<label>.json` and the
pose it scored to `<dir>/pose/`; the report also goes to logcat, each line
prefixed `TURNIP_EVAL`. `TURNIP_EVAL_REUSE_POSE=1` re-runs
detection on that saved pose instead of scoring the footage again — the
quick loop for a threshold change — and `TURNIP_EVAL_PEOPLE=everyone`
follows everyone instead of one person.

## Lint

Android Lint runs in CI on every PR (`./gradlew lintDebug`) with warnings as
errors — the counterpart of `turnip-ios`'s `swiftlint lint --strict`. Its
configuration is `app/lint.xml`; each suppression there records why. Kotlin
style follows `.editorconfig` (ktlint's official style).

## Code organization

`app/src/main/java/com/hoiekim/turnip/` holds one package per domain, flat,
named for the domain they own (`app`, `camera`, `clipeditor`, `cliplist`,
`contribution`, `designsystem`, `drafts`, `foundation`, `home`, `livepose`,
`media`, `modelupdates`, `nameclips`, `personalization`, `photos`, `pose`,
`processing`, `profile`, `settings`, `spinach`, `trickdetection`, `trickmodel`).
`ci_scripts/check-directory-list.sh` compares that list against the tree on
every PR, so adding a package without naming it here fails CI.

The packages are `turnip-ios`'s `Turnip/` directories, lower-cased, so a file
in one app has its counterpart at the same place in the other. `foundation`
is Android-only: the small set of Apple types the port keeps (`CGRect`,
`CMTime`, …) and the platform seams (key-value store, HTTP transport, app
directories). See [`docs/PORTING.md`](docs/PORTING.md).

- A new screen or feature adds a new package. A package named for a screen
  keeps only that screen's composables, view model, and screen-private
  helpers.
- Shared pipeline infrastructure lives in its own domain package — never
  under a feature screen's package.

## Contributor License Agreement (CLA)

**No CLA is required.** Turnip is licensed under [Apache 2.0](LICENSE), and
Section 5 of that license already grants the project the necessary rights
to your contributions. By submitting a PR, you agree your contribution is
made under the terms of the Apache 2.0 license.

## Code of Conduct

This project follows the [Code of Conduct](CODE_OF_CONDUCT.md). By
participating, you're expected to uphold it.

## Reporting bugs and requesting features

Use the issue templates under `.github/ISSUE_TEMPLATE/`.

## Security issues

Do not open a public issue for security vulnerabilities. See
[SECURITY.md](SECURITY.md) for the responsible disclosure process.

### Credentials

This repository is public, so a credential committed to it is compromised the
moment it is pushed. Two things guard against that, and neither replaces
reading your own diff:

- `ci_scripts/scan-secrets.sh` runs in CI on every pull request over the
  commits the branch adds. Run it locally the same way CI does:

  ```bash
  ci_scripts/install-gitleaks.sh "$HOME/.local"
  PATH="$HOME/.local/bin:$PATH" ci_scripts/scan-secrets.sh origin/main
  ```

- `.gitignore` covers the signing and API credential material an Android
  project accumulates — keystores (`*.jks`, `*.keystore`), `keystore.properties`,
  `google-services.json`, `.env` and their siblings.

If a credential does reach a branch, treat it as leaked: rotate it first, and
only then worry about the history.
