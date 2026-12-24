# Releasing to Google Play

Every push to `main` (and every manual run of the **Release** workflow) builds
a release App Bundle, signs it with the Play upload key, uploads it to Play's
**internal testing** track and rolls it out to that track's testers. This is
the Android counterpart of turnip-ios's Xcode Cloud workflow, which archives
each push to `main`, uploads it to App Store Connect and releases it to the
TestFlight group. The workflow is
[`.github/workflows/release.yml`](../.github/workflows/release.yml).

Without the secrets below (a fork, or this repository before the setup is
done), the workflow reports "Release skipped" and finishes green. It never runs
on pull requests, and a manual run from any branch but `main` is skipped.

## What the workflow does

1. Checks that every release secret is set; otherwise stops with a notice.
2. Downloads the RTMPose-t pose models and calibration table (`downloadPoseModel`,
   which verifies each SHA-256 checksum). A release without them cannot run pose
   analysis, so a failed download fails the run (CI skips the models; a release
   must not).
3. Runs the unit tests.
4. Decodes the upload keystore into the runner's temporary directory and runs
   `./gradlew bundleRelease -Pturnip.versionCode=<code>
   -Pturnip.uploadKeystore=<path> -Pturnip.googleServerClientId=<ID>`, with
   the passwords and alias in the environment. The ID comes from a repository
   variable and is empty until it is set (see "Turning on Sign in with Google"
   below). It refuses a bundle that came out debug-signed.
5. Uploads the bundle and its R8 mapping file to the `internal` track with
   release status `completed`, which makes it available to the track's testers
   at once.

### versionCode

Play refuses a bundle whose `versionCode` it has already seen. The workflow
sets it to `100 + the workflow's run number` (`VERSION_CODE_OFFSET` in
`release.yml`), so each run uploads a higher code than the last. Bundles
uploaded by hand before the workflow existed must have used codes below 100; if
one used 100 or more, raise `VERSION_CODE_OFFSET` above it.

Re-running a run reuses its run number, so re-running one whose upload already
succeeded is refused by Play as a duplicate; start a new run instead
(**Actions → Release → Run workflow**).

Local builds are unaffected: without `-Pturnip.versionCode` the code is `1`,
and without `-Pturnip.uploadKeystore` the release build is debug-signed, so
`./gradlew installRelease` still works with nothing set up.

`versionName` (the release name testers see, iOS's `MARKETING_VERSION`) is
still set by hand in `app/build.gradle.kts`.

## One-time setup

### 1. Create the app and upload the first bundle by hand

The Play Developer API can only publish to an app that already has a bundle,
so the very first one goes up through Play Console:

1. In [Play Console](https://play.google.com/console), **Create app**, with the
   package `com.hoiekim.turnip`.
2. Create an upload key, if there isn't one yet:

   ```sh
   keytool -genkeypair -v -keystore upload.jks -alias upload \
     -keyalg RSA -keysize 4096 -validity 10000
   ```

   Keep `upload.jks` and its passwords outside the repository (the
   `.gitignore` refuses `*.jks`, and CI's secret scan runs on every PR).
3. Build a signed bundle locally with that key:

   ```sh
   export TURNIP_UPLOAD_STORE_PASSWORD=… TURNIP_UPLOAD_KEY_ALIAS=upload TURNIP_UPLOAD_KEY_PASSWORD=…
   ./gradlew bundleRelease -Pturnip.versionCode=1 -Pturnip.uploadKeystore=/path/to/upload.jks
   ```

4. In Play Console, **Test and release → Testing → Internal testing → Create
   new release**. Accept **Play App Signing** when asked (Google keeps the app
   signing key; this key becomes the upload key), upload
   `app/build/outputs/bundle/release/app-release.aab`, and roll it out.

From then on every upload, by hand or by the workflow, must be signed with this
same upload key.

### 2. Create the internal testers list

1. In Play Console, **Test and release → Testing → Internal testing →
   Testers**.
2. **Create email list**, name it (for example "Turnip internal"), and add the
   testers' Google account addresses (up to 100).
3. Tick the list for the track and **Save**.
4. Copy the **opt-in link** on the same page and send it to the testers. Each
   tester opens it once, accepts, and then installs and updates Turnip from the
   Play Store like any other app.

### 3. Give the workflow API access: a service account

1. In [Google Cloud console](https://console.cloud.google.com), pick or create
   a project, and enable the **Google Play Android Developer API** for it
   (**APIs & Services → Library**).
2. **IAM & Admin → Service accounts → Create service account**, for example
   `turnip-play-release`. It needs no Google Cloud roles.
3. Open the account, **Keys → Add key → Create new key → JSON**, and download
   the key file. It is a credential: keep it out of the repository and delete
   the local copy once it is stored as a secret below.
4. In Play Console, **Users and permissions → Invite new users**, enter the
   service account's email address (`…@….iam.gserviceaccount.com`), and under
   **App permissions** add Turnip with these permissions:
   - **View app information and download bulk reports (read-only)**
   - **Release apps to testing tracks**

   Nothing more: the workflow publishes to the internal track only. (Add
   **Release to production, exclude devices, and use Play App Signing** only if
   the workflow is later extended to production.)
5. **Invite user**. Permissions can take up to a day to start working for the
   API; an upload refused with "The caller does not have permission" right
   after setup usually just needs that time.

### 4. Add the GitHub Actions secrets

In the repository, **Settings → Secrets and variables → Actions → New
repository secret**, add exactly these five:

| Secret | Value |
|---|---|
| `PLAY_UPLOAD_KEYSTORE_BASE64` | The upload keystore, base64-encoded on one line: `base64 -w0 upload.jks` (macOS: `base64 -i upload.jks`) |
| `PLAY_UPLOAD_KEYSTORE_PASSWORD` | The keystore's password |
| `PLAY_UPLOAD_KEY_ALIAS` | The key's alias (`upload` in the command above) |
| `PLAY_UPLOAD_KEY_PASSWORD` | The key's password (the same as the keystore's unless you chose another) |
| `PLAY_SERVICE_ACCOUNT_JSON` | The whole contents of the service account's JSON key file |

Never commit a keystore, the service account key or a `google-services.json`;
`.gitignore` refuses them and the secret scan in `ci.yml` fails a PR that adds
one.

### 5. Run it

Push to `main`, or **Actions → Release → Run workflow**. The run's summary
shows the `versionCode` it built; the release then appears under **Internal
testing** in Play Console, and testers get the update from the Play Store.

## Turning on Sign in with Google

Contributing signs in with Google, and release builds leave that off until the
repository variable `TURNIP_GOOGLE_SERVER_CLIENT_ID` is set. Its value is the
Google OAuth **web** client ID, the same one set as `turnip-farm`'s
`GOOGLE_CLIENT_ID` (it ends in `.apps.googleusercontent.com`). A client ID
isn't secret, so it's a variable, not a secret.

Set it only when all of these hold, because the next build ships with sign-in
on:

- `turnip-farm` has `GOOGLE_CLIENT_ID` set to the same ID:
  `https://turnip.hoie.kim/api/auth/web` shows it.
- The Google Cloud project with that web client also has an **Android** OAuth
  client for `com.hoiekim.turnip` with the SHA-1 of Play's app signing key
  (Play Console, **Test and release → App integrity → Play app signing → Settings**).
  Without it, Google refuses sign-in in every build Play delivers.
- The privacy page and Play's Data safety form cover contributing.

Then, in the repository, **Settings → Secrets and variables → Actions →
Variables → New repository variable**: name `TURNIP_GOOGLE_SERVER_CLIENT_ID`,
the ID as its value. The next run's log prints "Sign in with Google: on". To
turn it off again, delete the variable; the next build ships without it.

## Store listing graphics

The Play listing's graphics are generated from the repository, like turnip-ios's
App Store screenshots, under [`marketing/play-store/`](../marketing/play-store/);
its README says how to regenerate them.
