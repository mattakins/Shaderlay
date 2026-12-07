<h1 align="center"><img src="docs/images/wordmark.png" alt="Shaderlay" width="420"></h1>

RetroArch slang shaders over any app on Android: CRT, LCD and scanline effects on top of standalone emulators and Android games.

Built for retro handhelds (Retroid, Anbernic, AYN, AYANEO) on Android 12 and newer.

## How it works

1. **Capture.** Android's screen capture mirrors the display into a GPU buffer, with no copy.
2. **Find the game.** Shaderlay finds the game's image on screen and its original resolution. Emulators that scale with whole-number nearest-neighbor only change color every *k* pixels, which gives the scale away.
3. **Shade.** The game area is cropped and scaled back to its original pixels, then run through [librashader](https://github.com/SnowflakePowered/librashader), the same slang shader runtime RetroArch's presets are written for.
4. **Draw.** The result goes to an accessibility overlay that:
   - draws at full opacity;
   - lets touches through;
   - is left out of the screen capture, so the shader never shades its own output.

## Features

- **Shaders.** 54 bundled presets picked for handhelds:
  - CRT: zfast, crt-geom, Lottes, easymode, guest-advanced, royale-fast, and more.
  - LCD grids and Game Boy/GBA/DS looks.
  - Color correction.
  - Sharp scaling.
- **Full library.** One-tap download of all of libretro's slang-shaders (about 2,600 presets, 55 MB).
- **Your folders.** Import any folder of `.slangp` presets, such as RetroArch's.
- **Parameters.** Live editing of every shader parameter, saved per preset.
- **Placement.** The shaded image can go:
  - exactly over the game;
  - at the largest whole-number scale, with bars on all sides;
  - fitted to the screen;
  - stretched to the screen.
- **Per-app profiles**, switched automatically when an app comes to the front.
- **Screenshots** that include the shader: a saved image of the shaded frame, or a normal system screenshot.
- **Quick Settings tile** and notification controls.
- **Layouts** for wide (16:9) screens, and for small or 4:3 screens like the Pocket Classic and Pocket Vert.

## Setup

1. Install the APK.
2. Open Shaderlay and tap **Open Accessibility**, then turn on Shaderlay.
   - On Android 13+, if the toggle is grayed out, open App info, tap ⋮, then **Allow restricted settings**.
3. Tap **Start** and allow screen capture.
4. Open a game.

For best results, set your emulator to integer or nearest-neighbor scaling with its own shaders off.

## Limits

- **Android 12+ only.** Keeping the overlay out of the capture uses a SurfaceFlinger layer flag Android 11 doesn't have.
- **Hidden API.** That flag isn't public API, so a vendor ROM could block it.
- **Latency.** Screen capture adds a frame or two.
- **DRM.** Protected video captures as black.

## Building

Requirements:
- JDK 17+
- Android SDK with NDK 28.2
- Rust stable with the `aarch64-linux-android` target
- [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk)

```bash
./gradlew assembleDebug
```

Gradle builds the Rust engine (`engine/`) with cargo-ndk before packaging. Engine unit tests run on the host:

```bash
cd engine && cargo test --lib
```

To refresh the bundled shaders from a slang-shaders checkout:

```bash
python3 tools/bundle_shaders.py ../slang-shaders app/src/main/assets/shaders tools/bundled-presets.txt
```

## Project layout

| Path | What |
|---|---|
| `engine/` | Rust: EGL/GLES setup, zero-copy capture import, game detection, librashader filter chain, JNI |
| `app/src/main/java/.../service/` | Capture service, accessibility overlay, Quick Settings tile |
| `app/src/main/java/.../core/` | Session controller and per-app profiles |
| `app/src/main/java/.../shaders/` | Shader library: bundled, downloaded and imported presets |
| `app/src/main/java/.../ui/` | Compose UI |
| `app/src/debug/` | Test pattern and adb hooks for QA |

## Licenses

| Component | License |
|---|---|
| Shaderlay | MIT |
| [librashader](https://github.com/SnowflakePowered/librashader) | MPL-2.0 |
| [slang-shaders](https://github.com/libretro/slang-shaders) | Each shader carries its own license, mostly GPL, MIT or public domain; see its file header |
| [Inter](https://rsms.me/inter/) | SIL Open Font License 1.1 |
| [HiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass) | Apache-2.0 |
