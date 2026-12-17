# Porting guide: turnip-ios → turnip-android

This app is a port of [`hoiekim/turnip-ios`](https://github.com/hoiekim/turnip-ios). Functionality is identical;
the UI follows the same pattern and differs only where a component is the operating system's own. This guide is
the contract every part of the port follows, so code ported separately fits together without renaming.

The iOS checkout used for the port lives at `/home/user/turnip-ios` (Swift sources in `Turnip/`, unit tests in
`TurnipTests/`, UI tests in `TurnipUITests/`, design docs in `docs/`). The iOS design docs stay the design
reference; read the section of `docs/UIUX.md`, `docs/DESIGN.md` etc. that a screen or type points to.

## 1. Layout

| iOS | Android |
| --- | --- |
| `Turnip/<Domain>/X.swift` | `app/src/main/java/com/hoiekim/turnip/<domain>/X.kt` |
| `TurnipTests/XTests.swift` (logic) | `app/src/test/java/com/hoiekim/turnip/<domain>/XTests.kt` (plain JVM, JUnit4) |
| `TurnipTests/XTests.swift` (needs real codecs, LiteRT, camera, MediaStore) | `app/src/androidTest/java/com/hoiekim/turnip/<domain>/XTests.kt` (instrumented, on a device or emulator) |
| `TurnipUITests/*.swift` | `app/src/androidTest/java/com/hoiekim/turnip/uitests/*.kt` |
| `Turnip/Resources/*` | `app/src/main/res`, `AndroidManifest.xml` |
| `Turnip/Models/*.tflite` | `app/src/main/assets/models/` (fetched by the build, never committed) |

`<domain>` is the iOS directory name in lower case: `app`, `camera`, `clipeditor`, `cliplist`, `contribution`,
`designsystem`, `drafts`, `home`, `livepose`, `media`, `modelupdates`, `nameclips`, `personalization`, `photos`,
`pose`, `processing`, `profile`, `settings`, `trickdetection`, `trickmodel`. Shared Kotlin stand-ins for Apple
framework types live in `com.hoiekim.turnip.foundation` (§4). One Swift file becomes one Kotlin file of the same
name; a Swift file that only extends another domain's type puts the extension in its own domain's package.

Imports: every Swift type is module-wide, so a Kotlin file may wildcard-import any of the app's own packages
(`import com.hoiekim.turnip.pose.*`). `.editorconfig` allows exactly those wildcards.

## 2. Naming: mechanical, so separately ported code lines up

- **Types keep their Swift names**, nesting included (`ClipEditorViewModel.Mode` stays a nested type).
- **Members keep their Swift names**: properties, methods, static members, enum cases.
- **Parameters take the Swift parameter's internal name** (`func crop(for window: TrickWindow)` →
  `fun crop(window: TrickWindow)`), since Swift's external labels are often Kotlin keywords. Where Swift
  overloads differ only by label, name the Kotlin functions after the label (`init(seconds:)` /
  `init(frames:)` → companion `fun seconds(…)` / `fun frames(…)`).
- **`struct`** → `data class`, `let` → `val`, `var` → `var`. Swift structs are values: never mutate a shared
  instance. Prefer `val` + `copy(…)`; a Swift `var` stored property that callers mutate in place stays `var`
  only when the instance is never shared. Arrays and dictionaries are read-only `List`/`Map` in stored
  properties (copy on change), `MutableList` only as locals.
- **`class`** → `class` (final by default). **`protocol`** → `interface`.
- **Caseless `enum`** used as a namespace → `object`.
- **Simple `enum`** → `enum class` with the Swift case names verbatim (lowerCamel: `AnalysisMode.realTime`).
  A raw value becomes `val rawValue: String` (or `Int`) and `init(rawValue:)` becomes
  `companion object { fun fromRawValue(rawValue: String): X? }`. `CaseIterable` → `entries`.
- **`enum` with associated values** → `sealed class` (or `sealed interface`) whose subclasses are the cases with
  the first letter upper-cased (`case failed(String)` → `data class Failed(…)`, `case idle` → `data object Idle`).
  Payload properties take the Swift label; an unlabeled payload is `value` (one) or `value0`, `value1`, … (more).
- **`Error` types** → a `sealed class XError(message) : Exception(message)` with cases as above, or a single
  `class XError : Exception` when Swift has one case. `throws` stays throws.
- **Computed properties** → `val x: T get() = …`. **`static let shared`** → `companion object { val shared by
  lazy { X() } }`, so call sites still read `X.shared`.
- **Extensions** → Kotlin extension functions/properties in the same package as the type when the extending
  file is in that domain, else in the extending file's package.
- **Optionals** → nullable types; `guard let x = … else { return }` → `val x = … ?: return`.
- `CGFloat`/`Double` → `Double`, `Float` → `Float`, `Int` → `Int`, `Int64` → `Long`, `UInt8` → `Int` (or `UByte`
  when bit-exact), `TimeInterval` → `TimeInterval` (a `Double` typealias in `foundation`).

## 3. Concurrency and state

- `async` → `suspend`. `Task { … }` → `scope.launch { … }`; `Task.detached` → `AppEnvironment.appScope.launch`
  (or an injected scope). `Task.isCancelled` / `checkCancellation()` → `currentCoroutineContext().ensureActive()`.
- `actor` → a class whose state is guarded by a `kotlinx.coroutines.sync.Mutex`, members `suspend`.
- `NSLock` / `OSAllocatedUnfairLock` → `java.util.concurrent.locks.ReentrantLock` + `withLock`, or `@Synchronized`.
- `@MainActor` → runs on `Dispatchers.Main`; a view model takes a `CoroutineScope` (default
  `CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)`) and has a `close()`/`cancel()` for what Swift
  does in `deinit` or `onDisappear`.
- `ObservableObject` + `@Published var x` → a plain class with `var x by mutableStateOf(…)` (Compose snapshot
  state; `private set` for `private(set)`). Compose reads it directly; JVM tests read it directly too.
- Combine publishers and `NotificationCenter` → `StateFlow`/`SharedFlow`, or callbacks where Swift used one.

## 4. Apple framework → Android

| iOS | Android (this repo) |
| --- | --- |
| `CGPoint`, `CGSize`, `CGRect`, `CGAffineTransform` | `foundation.CGPoint` … (same API; `CGRect.null` is `CGRect.nullRect`) |
| `CMTime`, `CMTimeRange` | `foundation.CMTime` (`CMTime(seconds:preferredTimescale:)` → `CMTime.of(seconds, timescale)`), `foundation.CMTimeRange` |
| `Date` | `java.time.Instant`; calendar days via `java.time.LocalDate` + `ZoneId.systemDefault()` (injectable in tests) |
| `UUID` | `java.util.UUID`; `uuidString` (upper-case, as Foundation writes it) from `foundation` |
| `Data` | `ByteArray` |
| `URL` (file) / `URL` (http) | `java.io.File` / `java.net.URI` |
| `UserDefaults` | `foundation.KeyValueStore` (`KeyValueStore.standard`; `InMemoryKeyValueStore` in tests) |
| `FileManager` directories | `foundation.AppDirectories` (`applicationSupport` is outside backups) |
| `JSONEncoder`/`JSONDecoder` + `Codable` | kotlinx.serialization with `foundation.TurnipJson`; wire formats sent to turnip-farm keep the iOS keys and encodings exactly |
| `URLSession` | `foundation.HttpTransport` (fake it in tests) |
| `os.Logger` | `foundation.TurnipLog(category)` |
| `CryptoKit.SHA256` | `foundation.sha256()` / `hexString()` |
| zlib gzip / crc32 | `java.util.zip.GZIPOutputStream` / `CRC32` |
| Keychain | Android Keystore-backed storage behind an interface (in-memory fake in tests) |
| `PHAsset` / Photos library | MediaStore videos: `photos.MediaAsset` (already in the tree: `localIdentifier` = the MediaStore id as a string, `contentUri` as a string) |
| Photos Limited access | Android 14 partial access (`READ_MEDIA_VISUAL_USER_SELECTED`) |
| Photos' delete confirmation | `MediaStore.createDeleteRequest` (the system's own confirmation) |
| Save to Photos / album | MediaStore insert into `Movies/<album>` with `IS_PENDING` |
| `AVPlayer` / `AVPlayerLayer` | Media3 `ExoPlayer` on a `TextureView`/`SurfaceView` |
| `AVAssetReader` frame decode | `MediaExtractor` + `MediaCodec` (frames as `Bitmap`/YUV) |
| `AVAssetExportSession` / video composition | Media3 `Transformer` (`ClippingConfiguration`, `Presentation`, a per-frame `MatrixTransformation`) |
| `AVCaptureSession` (+ movie, + video data output) | CameraX `Preview` + `VideoCapture<Recorder>` + `ImageAnalysis` |
| `CMMotionManager` | `SensorManager` (gravity / rotation vector) |
| `BGTaskScheduler` | WorkManager |
| Vision `VNDetectHorizonRequest` | an on-device horizon estimate of our own (no system equivalent) |
| Core ML trick model | `trickmodel.MLProgram`: an interpreter for the ops turnip-ml's `export_coreml.py` emits, reading the same OTA `.mlpackage` |
| TensorFlowLiteSwift | LiteRT `org.tensorflow.lite.Interpreter` |
| Sign in with Apple | Credential Manager, Sign in with Google (`BuildConfig.TURNIP_GOOGLE_SERVER_CLIENT_ID`) |
| `Info.plist` keys | `BuildConfig` fields (`TURNIP_FARM_ENDPOINT`, `TURNIP_MODEL_UPDATE_ENDPOINT`) |
| iPhone Duo vertical bar / status corner | not ported: Android lays system bars out itself through window insets |
| Liquid Glass / materials | translucent dark surfaces (`designsystem`) |
| Xcode Cloud: archive each push to `main`, upload to App Store Connect, release to the TestFlight group | `.github/workflows/release.yml`: a signed release bundle for each push to `main`, uploaded to Play's internal testing track and rolled out to its testers ([`RELEASING.md`](RELEASING.md)) |
| App Store screenshots (`marketing/app-store/`, the `ScreenshotHarness` scenes) | Play listing graphics (`marketing/play-store/`), the same scenes rendered on the JVM with Paparazzi |

## 5. UI

- One `ComponentActivity` (`app.MainActivity`) hosting Compose, always dark, black backgrounds, edge to edge.
  The activity survives configuration changes, so `remember { … }` lives as long as a SwiftUI `@StateObject`.
- A SwiftUI `View` struct becomes a `@Composable fun` of the same name whose parameters are the view's init
  parameters. `@State` → `remember { mutableStateOf(…) }`; `@StateObject` → `remember { … }` plus a
  `DisposableEffect` for teardown; `@Binding` → a value and an `on…Change` lambda; `@Environment(\.dismiss)` →
  an `onDismiss` lambda. View-private helper views become private composables in the same file.
- A SwiftUI view's `static` members (helpers its tests call, like `VideoTileView.accessibilityLabel(…)`) go in
  an `object` of the view's own name beside the composable (`object VideoTileView { fun accessibilityLabel(…) }`
  next to `@Composable fun VideoTileView(…)`): Kotlin keeps the two apart, and call sites read as on iOS.
- Navigation is state-driven, as on iOS: the root pager (Profile | Home), Home's destinations flying over it,
  the Profile's pushed screens. No navigation library; system Back (`BackHandler`) does what the screen's back
  chevron does.
- SF Symbols → the nearest `androidx.compose.material.icons` icon. System sheets, alerts, menus and pickers →
  Material 3 `ModalBottomSheet`, `AlertDialog`, `DropdownMenu`. Haptics → `LocalHapticFeedback`.
- `accessibilityLabel` → `semantics { contentDescription = … }`; `accessibilityValue` → `stateDescription`;
  `accessibilityIdentifier` → `Modifier.testTag("<same string>")` (the root sets `testTagsAsResourceId`).
  Announcements → `View.announceForAccessibility` through `designsystem.AccessibilityAnnouncement`.
- Screens built in separate parts call each other through fixed signatures (the UI contract the screens were ported against). Shared UI pieces:
  `app/VerticalBar.kt` (the side system bar a screen lays its top controls down), `media/BareVideoPlayerView.kt`
  (the chrome-less video surface on a `TextureView`), and CompositionLocal "reporters" in place of SwiftUI
  preference keys that flow up (`LocalProcessingPlayerReporter`, `LocalProcessingVideoFrameReporter`,
  `LocalClipEditorCropMarkerFrameReporter`).
- Where Swift branches on `#available(iOS 26.0, *)`, the iOS 26 design is ported and the fallback dropped; Liquid
  Glass becomes `designsystem`'s `SurfaceMaterial`.
- **Copy is the iOS copy**, word for word, except where it names the platform: "iPhone" → "phone",
  the Photos app/library → "Gallery"/"your gallery", "Sign in with Apple" → "Sign in with Google",
  "Settings" (the system app) → "system settings".

## 6. Tests

- Port **every** test of the domain's XCTest files, same test names in lowerCamel without the `test` prefix
  being required (`testFoo` → `foo` or keep `testFoo`), same fixtures and same expected values. A test that
  needs something only a device has (a real codec, LiteRT, the camera) goes to `androidTest` unchanged in
  substance. Drop a test only when its subject is not ported (§4's "not ported"), and say so in the file.
- JUnit4 (`org.junit.Test`, `org.junit.Assert.*`; note JUnit's expected-first argument order).
  `XCTAssertEqual(a, b, accuracy: e)` → `assertEquals(b, a, e)`. Async → `kotlinx.coroutines.test.runTest`;
  `@MainActor` tests set `Dispatchers.setMain(…)` in `@Before` and reset in `@After`.
- **No Robolectric** (Maven Central refuses its SDK jars to shared CI IPs). JVM tests are plain Kotlin: keep
  `android.*` out of logic and view models the way the iOS code keeps UIKit out of them, behind an interface
  the app implements with the platform and the test fakes (as the iOS tests fake `PHPhotoLibrary`,
  `URLSession`, `UserDefaults`). `android.*` calls return defaults in JVM tests (`isReturnDefaultValues`), so a
  stray one fails quietly: don't rely on it. A test that genuinely needs Android (Context, MediaStore, codecs,
  LiteRT, Compose UI) goes to `androidTest`.
- Test helpers (`PoseFixture`, `FarmTestDoubles`, `FollowCropFixture`, `TrickDetectionScore`, …) port beside the
  tests of the domain that owns them, in the same package, and other domains import them.

## 7. Working in parallel

The port was built by parts, each in its own git worktree, and merged. A part that needed types from a domain
another part owned, and that didn't exist in the tree yet, declared them as **stubs** under `app/src/stubs/java/…`
in that domain's package: the Swift declaration's API mirrored by the rules above, bodies `TODO("stub")`, never real
logic. The owner deleted them when it implemented the same signatures, so the merged tree has no stubs and no stubs
source set. Work split the same way again follows the same rule (add `getByName("main").kotlin.directories.add(
"src/stubs/java")` back for the duration), and a part never edits another domain's real files.
