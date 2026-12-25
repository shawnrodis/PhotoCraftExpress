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

The shots above are from my phone. The app also has a Capture all
sections button (in the About dialog and the editor menu) that
walks home, the editor once per tool tab — Looks, Adjustments,
Heal, Crop, Smooth, Face, and the rest — and Collage, all with a
sample photo built into the app, saving each screen to my
Downloads folder so the shots never show my real library. The
same scenes render on my computer with `tools/screenshots.sh` when
I want a fresh set for this page.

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

No paywall, no sign-in, no cloud features, no ads. Editing happens
entirely on your device. The only network use is updates: the app
checks GitHub Releases when it opens and periodically while it stays
open (with backoff if a check fails), and a newer version — or a
patched build re-uploaded under the same version — downloads
automatically, is verified against GitHub's published size and SHA-256
digest, and is handed to the system installer with no in-app tap.
Android still shows its own install confirmation; no sideloaded app
can skip that. There is no staged-rollout wait and no deferral: the download and verification run as soon as an update is
detected, even while I'm editing or in fullscreen —
that part is silent and steals no focus. Only presenting the
installer waits out fullscreen; the About dialog's Check for
updates and Reinstall / patch buttons bypass even that. Before updating, the
app saves the current build for rollback — Android won't install an
older version over a newer one, so rollback only undoes a same-version
patch. A short what's-new note shows once after an update lands.

For bug reports there is a diagnostics log (About dialog, on by
default, can be turned off): a small rotating local file recording
startup, update checks, photo opens, saves, exports and crashes —
file names only, no photos. Copy or share it from the About dialog;
nothing is sent anywhere unless you do.

## Release notes

**Patched (2026-12-24):** v0.2.11 re-uploaded again. Updating is now visible: a banner on every screen shows while an update downloads, waits out fullscreen, or is ready for the system installer (it already checked on opening, on return after an hour, and periodically — it just did so silently). Diagnostics now carries the fleet update line.


Older version notes live on the
[Releases page](https://github.com/shawnrodis/PhotoCraftExpress/releases).
Recent work focused on the continuous Looks and Adjustments strips, live
slider previews, and crop handles that track your finger while zoomed.

v0.2.11 (2026-12-24): automatic updates as described above, plus a
smaller arm64 download (the universal APK is still published, so older
copies update normally). Also faster: thumbnails decode at display
size with a byte-bounded cache, collage previews render off the main
thread, the editor stops re-copying the source photo for its thumbnail
strips, and diagnostics logging no longer does disk I/O on the main
thread.

Patch (2026-12-24): v0.2.11 re-uploaded with the staged-rollout
wait removed — updates download and verify as soon as they are
detected, including while editing or in fullscreen. Only the
installer prompt still waits out fullscreen. Manual
buttons unchanged.

Patch (2026-12-24): v0.2.11 re-uploaded again after an
auto-install audit. Downloads now fail closed (no published
SHA-256 digest, no install) and the downloaded APK must really
be this app at the promised version. A permission-blocked
install attempt no longer starts the 24-hour presentation
cooldown. If a new build crash-loops on its first launches, the
saved previous build is re-presented automatically when Android
allows it (same-version patch only; Android refuses downgrades).

Patch (2026-12-24): v0.2.11 re-uploaded again with the
restart deferral removed — a detected update now
downloads, verifies, and presents the installer right away, editing or not. The only remaining presentation
deferral is fullscreen. Note: a build installed before this
patch still applies its old deferral to this one update —
use the About dialog's Check for updates to install it
immediately, after which no deferral applies.

Patch (2026-12-24): v0.2.11 re-uploaded again with lazy adjustment
thumbnails. The 18 adjustment demo thumbnails no longer all render
when a photo opens; like Looks, only the ones visible in the
Adjustments strip (plus immediate neighbours) render, on demand and
cached, so opening the editor — or never opening Adjustments — does
none of that work.

Patch (2026-12-24): v0.2.11 re-uploaded again. The rollback crash
watch now arms the moment the app opens, before the update check
or any network use, so a build that crash-loops on its first
launches is counted even offline. After a healthy install the
downloaded update APK and the saved rollback copy are deleted
instead of staying on disk (about 74 MB on arm64 phones).
Opening a photo no longer does its bitmap downscales on the main
thread, and face detection / person segmentation wait until the
first tool that needs them instead of running on every photo.
Returning to the app after more than an hour re-checks for
updates right away. The universal build is also never offered
over an arm64 install anymore — Android would refuse it as a
downgrade, so the app now waits for the next release instead of
looping on a doomed installer.

Patch (2026-12-24): v0.2.11 re-uploaded again with Capture all
sections (About dialog and editor menu). It walks home, the editor
on Looks, the editor on Adjustments, and Collage showing a sample
photo built into the app — never my real library — and saves each
screen to Downloads under a stable name, then puts back whatever I
was doing. That is how the screenshots above are made; the same
scenes also render off-device with `tools/screenshots.sh`. No
editing changes.

Patch (2026-12-24): v0.2.11 re-uploaded again. Capture all
sections now walks every editor tab (Looks, Adjustments, Heal,
Crop, Smooth, Face, Reshape, Makeup, Draw, Background, Insert
Objects, Overlays, Text, Stickers, Borders, Eyes) plus home and
Collage — one screenshot per tab in Downloads, sample photo
throughout. The old single-screen Screenshot button is gone from
the About dialog, the editor menu, and home. The README shots
above are now real captures from my phone. No editing changes.

Patch (2026-12-21): v0.2.10 re-uploaded with a new app icon (same fox,
dark charcoal background to match my other apps). No other changes.

Patch (2026-12-21): v0.2.10 re-uploaded again with the icon fixed for
Android adaptive icons — the fox now sits inside the safe zone on the
dark charcoal background, so launcher masks (circle, squircle, rounded
square) no longer clip its tails. Legacy and round icons got the same
inset treatment. No other changes.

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
