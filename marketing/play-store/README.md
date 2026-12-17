# Play Store listing graphics

Everything Play Console's **Main store listing** asks for besides text, made
the way turnip-ios makes its App Store screenshots
(`marketing/app-store/iphone-6.1/` there): from the app's own screens, with
demo state seeded in, so they can be remade when the UI changes.

| File | Play Console field | Size |
|---|---|---|
| `phone/1-home.png` … `phone/5-private.png` | Phone screenshots | 1080 × 1920 PNG (9:16) |
| `icon-512.png` | App icon | 512 × 512, 32-bit PNG |
| `feature-graphic.png` | Feature graphic | 1024 × 500 PNG, opaque |

The five screenshots are the App Store set's five scenes with the same
captions, "Photos" read as "gallery":

1. **Home** — the gallery grid.
2. **Detect** — Processing mid-run, the pose overlay on the frame.
3. **Clips** — the Clip List after detection.
4. **Crop** — the clip editor's crop over the athlete.
5. **Private** — the launch screen: the video never leaves the phone.

## Regenerating

```sh
marketing/play-store/generate.sh
```

It runs `PlayStoreGraphics` (`app/src/playStoreGraphics/`), which renders each
screen with [Paparazzi](https://github.com/cashapp/paparazzi) on the JVM at a
1080 × 2340 phone's resolution and frames it under its caption. No device or
emulator is involved, and a run renders the same bytes from the same sources.
Paparazzi joins the build only with `-Pturnip.playStoreGraphics`, which the
script passes; CI's build and unit tests never load it.

Look at every image before committing it: the renderer is Android's own
layout library, but it is not a device, and a screen that reaches for a
platform service it lacks (a player, a decoder) can render empty rather than
fail.

## What the screens show

The screens are the real composables (`HomeView`'s gallery, `ProcessingView`,
`ClipListView`, `ClipEditorView`) over fakes of their media: a library of
fifteen videos, a scripted analysis run held at frame 215 of 362, a clip
reader and an editor player that answer with stills.

The stills (`app/src/playStoreGraphics/resources/demo/`) are the footage the
App Store screenshots show, cut out of turnip-ios's set clear of the iOS
screens' own badges and buttons by `scripts/extract_demo_frames.py`:

```sh
python3 marketing/play-store/scripts/extract_demo_frames.py <path to a turnip-ios checkout>
```

The Detect still keeps the pose overlay the iOS app drew on that frame; the
Android screen draws none of its own over it.

The icon is the launcher icon's artwork as a launcher shows it: the 72 dp safe
zone of the adaptive icon's 108 dp foreground
(`app/src/main/res/mipmap-xxxhdpi/ic_launcher_foreground.png`) over its
background color, which is the iOS icon. The feature graphic sets the site's
wordmark (`site/assets/wordmark.png`) beside two of the screens.
