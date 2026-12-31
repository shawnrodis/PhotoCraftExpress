<p align="center">
  <img src="assets/icon-readme.png" alt="PhotoCraft Express app icon" width="120">
</p>

# PhotoCraft Express

A free Android photo editor (Kotlin + Jetpack Compose) modeled on the
Photoshop Express layout: a home photo grid, dark editor chrome, and a
bottom tool carousel. All code and icons are original.

I wanted that style of editor on my phone without a paywall, an account,
or anything phoning home, so I built one.

Latest version: **v0.2.11**.

## Download and install

Grab the `.apk` from the
[latest release](https://github.com/shawnrodis/PhotoCraftExpress/releases/latest)
and install it. Most phones are arm64 — the `_arm64-v8a.apk` is the
smaller download; the plain `.apk` works on everything. Android will
ask you to allow installs from your browser or file manager the first
time. There is no Play Store listing.

## Screenshots

| Home | Looks | Adjustments | Heal |
| --- | --- | --- | --- |
| <img src="assets/screenshots/photocraft-home-v2.png" alt="Home screen" width="200"> | <img src="assets/screenshots/photocraft-looks-v2.png" alt="Looks screen" width="200"> | <img src="assets/screenshots/photocraft-adjustments-v2.png" alt="Adjustments screen" width="200"> | <img src="assets/screenshots/photocraft-heal-v2.png" alt="Heal screen" width="200"> |

| Crop | Smooth | Face | Reshape |
| --- | --- | --- | --- |
| <img src="assets/screenshots/photocraft-crop-v2.png" alt="Crop screen" width="200"> | <img src="assets/screenshots/photocraft-smooth-v2.png" alt="Smooth screen" width="200"> | <img src="assets/screenshots/photocraft-face-v2.png" alt="Face screen" width="200"> | <img src="assets/screenshots/photocraft-reshape-v2.png" alt="Reshape screen" width="200"> |

| Draw | Background | Insert Objects | Overlays |
| --- | --- | --- | --- |
| <img src="assets/screenshots/photocraft-draw-v2.png" alt="Draw screen" width="200"> | <img src="assets/screenshots/photocraft-background-v2.png" alt="Background screen" width="200"> | <img src="assets/screenshots/photocraft-insert-objects-v2.png" alt="Insert Objects screen" width="200"> | <img src="assets/screenshots/photocraft-overlays-v2.png" alt="Overlays screen" width="200"> |

| Text | Stickers | Borders | Eyes |
| --- | --- | --- | --- |
| <img src="assets/screenshots/photocraft-text-v2.png" alt="Text screen" width="200"> | <img src="assets/screenshots/photocraft-stickers-v2.png" alt="Stickers screen" width="200"> | <img src="assets/screenshots/photocraft-borders-v2.png" alt="Borders screen" width="200"> | <img src="assets/screenshots/photocraft-eyes-v2.png" alt="Eyes screen" width="200"> |

| Collage |
| --- |
| <img src="assets/screenshots/photocraft-collage-v2.png" alt="Collage screen" width="200"> |

Screenshots are from my phone, taken with the app's Capture all sections button using a built-in sample photo, so my real library never shows.

## What's in it

- **Looks:** 87 presets in 13 categories (Normal, HDR, Black & White,
  Portrait, Matte, Nature, Warm, Duo Tone, and more), each with a live
  thumbnail from your photo and a 0 to 100 intensity slider. Save your
  own adjustments as a named Look under My Looks.
- **Adjustments:** 18 adjustments (exposure, contrast, temperature,
  vibrance, clarity, dehaze, grain, noise reduction, and others) plus
  Split Tone, Color Mix (8 channels), Blur, and Vignette. Sliders preview
  live while you drag and commit once when you let go. Subject and
  Background masks use on-device person segmentation.
- **Crop:** aspect ratios including Device and social sizes, rotate, flip, free crop
  with corner and edge handles, pinch zoom while cropping, and a
  Transform tab for perspective correction.
- **More tools:** Heal (tap a blemish, or scrub with the heal brush),
  Smooth, Face, Reshape, Makeup, Draw (doodle presets — Pen, Marker,
  Neon, Chalk — plus a custom brush and eraser),
  Background blur/replace, Insert Objects, Overlays, Text, Stickers,
  Borders, and red/pet eye correction. Undo and redo cover everything.
- **Collage:** combine up to 9 photos in Grid, Rows or Columns layouts
  with spacing and background colour, then save or share.
- **Export:** JPEG or PNG at original or reduced size, save to gallery,
  share, set as wallpaper, or print.

A few limits worth knowing: Background and the Subject mask only work
when a person is in the photo, Smooth softens the whole photo rather
than just a face, and Heal is a simple spot heal, not AI inpainting.

## Free, offline, no account

No paywall, no sign-in, no cloud, no ads. Editing is all on-device. The only network use is updates — the app checks GitHub when it opens and periodically after that, downloads and verifies a new version (or a same-version patch), and hands it to Android's installer, which still asks you to confirm. Only fullscreen holds the installer prompt; Check for updates / Reinstall in About skip even that.

There's a diagnostics log in About (on by default, can be turned off) for bug reports: startup, updates, saves, crashes — file names only, no photos. Nothing is sent unless you copy, share, or send it yourself.

## Release notes

Latest is **v0.2.11** (patched 2026-12-31: updates now download a small delta against the copy already on the phone when one is offered, verified with a full-download fallback, and crash reports flag missing-class/resource failures; patched 2026-12-30: Send log in About → Diagnostics, crash reports to Downloads, update banner on every screen, smaller arm64 download). Full notes for every version are on the [Releases page](https://github.com/shawnrodis/PhotoCraftExpress/releases).

## Building

JDK 17, Gradle 8.7, Android SDK 35. Package
`com.shawnrodis.photocraftexpress`, minSdk 26, targetSdk 35.

```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
./tools/screenshots.sh   # regenerate assets/screenshots/
```

## Credits and license

The adjustment math adapts work from
[PhotoCraft](https://github.com/storytold/photocraft) by storytold / the
ArtCraft Team (MIT OR Apache-2.0), reimplemented in Kotlin. See `NOTICE`
and `licenses/` for details. The interface follows Photoshop Express's
layout with original artwork. This app is not affiliated with or
endorsed by storytold/ArtCraft or Adobe Inc.

PhotoCraft Express is licensed under the GPL-3.0. See `LICENSE`.

## Donations

The app is free and will stay that way. If it helped you, a tip is
appreciated but never expected:
[Venmo @Shawn-Rodis](https://venmo.com/u/Shawn-Rodis) ·
[Cash App $ShawnRodis](https://cash.app/$ShawnRodis)
