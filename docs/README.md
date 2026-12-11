# Design documents

The product documents in this directory — `DESIGN.md`, `UIUX.md`,
`EXPANSION_TRANSITIONS.md`, `LIVE_POSE.md`, `MULTI_PERSON.md`,
`PROFILE_DESIGN.md`, `CONTRIBUTION_DESIGN.md`, `PERSONALIZATION_DESIGN.md`,
`SCRUB_DESIGN.md`, `ACCESSIBILITY.md` and `PRIVACY.md` — are shared with
[`turnip-ios`](https://github.com/hoiekim/turnip-ios), whose copies are the
originals. Turnip is one product on two platforms: the same screens, the same
detection pipeline, the same thresholds, the same copy, and the same farm.

They are written in iOS terms (SwiftUI, AVFoundation, PhotoKit, Sign in with
Apple, Swift type and file paths under `Turnip/`). This app keeps every Swift
type's name, so a type a document names is the Kotlin class of the same name
under `app/src/main/java/com/hoiekim/turnip/<domain>/` (the domain directory
lower-cased), and a test it names is the Kotlin test class of the same name.
[`PORTING.md`](PORTING.md) is the map for everything else: how each Apple
framework maps onto its Android counterpart, and the few places the Android
app differs because the platform does.

A change to the product starts in the shared documents. When one changes on
`turnip-ios`, copy it here in the same change that brings this app in line.
