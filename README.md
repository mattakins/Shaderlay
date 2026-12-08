<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/wordmark.png">
    <source media="(prefers-color-scheme: light)" srcset="docs/images/wordmark-light.png">
    <img src="docs/images/wordmark-light.png" alt="Shaderlay" width="460">
  </picture>
</p>

<p align="center">
  <b>RetroArch shaders over any app on your Android handheld.</b><br>
  CRT, LCD and scanline looks for standalone emulators and Android games, no RetroArch required.
</p>

<p align="center">
  <a href="https://ko-fi.com/W7W51SGAZ2" target="_blank"><img height="36" style="border:0px;height:36px;" src="https://storage.ko-fi.com/cdn/kofi5.png?v=6" border="0" alt="Buy Me a Coffee at ko-fi.com"></a>
</p>

<p align="center">
  <img src="docs/images/hero-pokemon.png" alt="A Pokémon battle on a Retroid Pocket 5, split on the diagonal: the same frame through the Sunlight Shimmer shader above, the plain game below" height="340">
  <img src="docs/images/hero-windwaker.jpg" alt="The Wind Waker title screen in Dolphin on a Retroid Pocket 5, split on the diagonal: a curved CRT tube in a TV bezel from the Mega Bezel shader above, the plain game below" height="340">
  <br>
  <sub>Both on the Retroid Pocket 5, split on the diagonal: through Shaderlay above it, the emulator as is below (the shaded side brightened to match). Left: Pokémon Polished Crystal with Sunlight Shimmer. Right: The Wind Waker in Dolphin with Mega Bezel's curved tube and bezel.</sub>
</p>

## What it does

Standalone emulators and Android ports look great, but most can't load RetroArch's slang shaders. Shaderlay draws them on top instead:

- It finds the game on screen and works out its original resolution.
- It runs the shader on those original pixels.
- It draws the result over the game, full opacity, with touches passing straight through.

You pick a shader once, choose the apps to shade, and switch it on. Shaderlay applies it whenever one of those apps comes to the front.

## Features

- **57 bundled presets** picked for handhelds:
  - CRT: zfast, crt-geom, Lottes, easymode, guest-advanced, royale-fast and more.
  - LCD grids and Game Boy, GBA, DS and 3DS looks.
  - [Pixel Transparency](https://github.com/mattakins/Pixel-Transparency) with Sunlight Shimmer, whose glare follows the tilt of your device.
  - Color correction and sharp pixel-art scaling.
- **The full libretro library**: every slang preset, about 2,700, downloaded in one go (55 MB). That includes full TV bezels like Mega Bezel and koko-aio, which work on 3D games too:

  <img src="docs/images/windwaker-glass.jpg" alt="The Wind Waker title screen through Mega Bezel's Glass preset: a curved tube floating over a blurred glow of the game" width="460">
- **Your own folders**: import any folder of `.slangp` presets, such as RetroArch's.
- **Live preview**: see each shader on a test scene before it touches a game.
- **Live parameters**: every shader setting as a slider or switch, saved per preset.
- **Per-app shaders**: give any app its own shader and settings; they switch as apps come to the front.
- **App list**: games and emulators are shaded by default, everything else is left alone.
- **Placement**: over the game exactly, at the largest whole-number scale, fitted to the screen, or stretched.
- **Pause shortcut**: press a button combo (L3 + R3 by default) to pause shading over emulator menus, and again to resume. It also pauses by itself while the notification shade or the keyboard is open.
- **Screenshots with the shader**: from the Screenshot button in Shaderlay's notification.
- **Notification controls** to pause, resume and stop, and a **Quick Settings tile** to start and stop.
- **Four icon colors**: P1 green, P3 amber, P4 white and cyan, matched through the whole app.
- **Built for handhelds**: controller and D-pad navigation, and layouts for 16:9, 4:3 and square-ish screens.

## Setup

<p align="center">
  <img src="docs/images/setup.gif" alt="Shaderlay's welcome screen: the wordmark switches on like a CRT, then changes color as icon colors are picked" width="620">
</p>

The first launch walks you through it, one step per screen:

1. **Welcome**: pick an icon color.
2. **Accessibility**: turn on Shaderlay so it can draw over games. Setup moves on by itself once it's on.
   - If the switch is grayed out (Android 13 and newer, for apps installed outside an app store), open App info, tap ⋮ and choose **Allow restricted settings**.
3. **Notifications**: for the Screenshot, Pause and Stop buttons while you play.
4. **Apps**: choose which apps to shade.
5. **Shader**: the full library downloads, then you pick a shader with a live preview.
6. **Turn on**: Android asks to record the screen; Shaderlay only uses it to draw the shader.
7. **Pause shortcut**: the button combo that pauses shading, which you can try and change right there.
8. **Screenshots**: where to take screenshots that include the shader.

Open a game and it's shaded. If a permission gets switched off later, a **Finish setup** card appears with just that step, and **Run setup again** is on the Shaderlay page in the logo menu.

<table>
  <tr>
    <td><img src="docs/images/setup-welcome.png" alt="Setup welcome screen"></td>
    <td><img src="docs/images/pick-shader.png" alt="Picking a shader with a live preview"></td>
    <td><img src="docs/images/main-screen.png" alt="Main screen with the shader on"></td>
  </tr>
  <tr>
    <td align="center"><sub>Welcome</sub></td>
    <td align="center"><sub>Pick a shader</sub></td>
    <td align="center"><sub>Shading</sub></td>
  </tr>
</table>

### For the best results

- Set your emulator to **integer or nearest-neighbor scaling**, so Shaderlay can measure the original resolution exactly.
- Turn off the emulator's **own shaders and filters**, or they'll be shaded twice.
- Some heavy presets run slowly on weaker GPUs. Try the same preset in RetroArch on your device: if it struggles there, it will struggle here.

## Devices

- **Android 12 or newer.** Shaderlay keeps its overlay out of the screen capture with a feature Android 11 doesn't have.
- Tested on the **Retroid Pocket Classic** and **Retroid Pocket 5**. It should work on other Android handhelds (Anbernic, AYN, AYANEO and more), as well as phones and tablets.

## Install

There's no release build yet. To try it now, build it from source (below) and install the APK.

## How it works

```mermaid
flowchart LR
    A[Screen capture] -->|GPU buffer, no copy| B[Find the game]
    B -->|crop to original pixels| C[librashader]
    C -->|slang preset| D[Overlay]
    D -.->|left out of the capture| A
```

1. **Capture.** Android's screen capture mirrors the display into a GPU buffer that the engine reads directly, with no copy.
2. **Find the game.** An emulator scaling a 160×144 Game Boy screen by 6× only changes color every 6 pixels, which gives away both where the game is and its original size. Fractional scales like 7.5× are found too.
3. **Shade.** The game area is cropped back to its original pixels and run through [librashader](https://github.com/SnowflakePowered/librashader), the same slang runtime RetroArch's presets are written for, on OpenGL ES.
4. **Draw.** The result goes to an accessibility overlay that draws at full opacity, lets touches through, and is left out of the screen capture, so the shader never shades its own output.

## Limits

- **Latency.** Screen capture adds a frame or two.
- **Hidden API.** Leaving the overlay out of the capture uses an Android flag that isn't public API, so a vendor ROM could block it.
- **Protected video** (DRM) captures as black.
- **Capture prompt.** Android 14 asks for screen-recording permission each time Shaderlay starts.

## Building

Requirements:

- JDK 17 or newer
- Android SDK with NDK 28.2
- Rust stable with the `aarch64-linux-android` target
- [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk)

```bash
./gradlew assembleDebug
```

Gradle builds the Rust engine in `engine/` with cargo-ndk before packaging the APK. The engine's detection and layout tests run on your computer:

```bash
cd engine && cargo test --lib
```

To refresh the bundled shaders from a slang-shaders checkout:

```bash
python3 tools/bundle_shaders.py ../slang-shaders app/src/main/assets/shaders tools/bundled-presets.txt
```

### Project layout

| Path | What's there |
|---|---|
| `engine/` | Rust: EGL and OpenGL ES setup, zero-copy capture import, game detection, the librashader filter chain, JNI |
| `app/src/main/java/.../service/` | Capture service, accessibility overlay, Quick Settings tile |
| `app/src/main/java/.../core/` | Session controller, per-app profiles, app rules, icon colors |
| `app/src/main/java/.../shaders/` | Shader library: bundled, downloaded and imported presets |
| `app/src/main/java/.../ui/` | Compose UI, including first-run setup |
| `app/src/debug/` | Test pattern and adb hooks for testing on a device |
| `tools/` | Bundled preset list, shader bundling script, and a GLES vs Vulkan benchmark |

## Support

Shaderlay is free and open source. If it makes your games look better, you can buy me a coffee:

<a href="https://ko-fi.com/W7W51SGAZ2" target="_blank"><img height="36" style="border:0px;height:36px;" src="https://storage.ko-fi.com/cdn/kofi5.png?v=6" border="0" alt="Buy Me a Coffee at ko-fi.com"></a>

Also by me: [Pixel Transparency](https://github.com/mattakins/Pixel-Transparency), a Game Boy Color LCD shader for RetroArch, bundled with Shaderlay.

## Licenses

| Component | License |
|---|---|
| Shaderlay | MIT |
| [librashader](https://github.com/SnowflakePowered/librashader) | MPL-2.0 |
| [slang-shaders](https://github.com/libretro/slang-shaders) | Each shader has its own license, mostly GPL, MIT or public domain; see its file header |
| [Inter](https://rsms.me/inter/) | SIL Open Font License 1.1 |
| [HiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass) | Apache-2.0 |
