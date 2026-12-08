# Contributing

## Setup

- JDK 17+
- Android SDK with NDK 28.2
- Rust stable with the `aarch64-linux-android` target
- `cargo install cargo-ndk`

```bash
./gradlew assembleDebug
cd engine && cargo test --lib
```

## Where things live

See the project layout table in [README.md](README.md).

Most changes fall into one of these places:

- **Rendering or detection:** `engine/src/`. Add a host test in `detect.rs` or `layout.rs` when the logic is pure.
- **Services, profiles, the shader library:** `app/src/main/java/com/shaderlay/app/`.
- **Bundled shaders:** edit `tools/bundled-presets.txt` and rerun `tools/bundle_shaders.py`.

## Testing on a device

The debug build (`com.shaderlay.app.debug`) includes a test pattern and adb hooks:

- **Accessibility:** turn on the overlay service by appending to the existing value, and quote the whole remote command or it gets mangled:
  `adb shell "settings put secure enabled_accessibility_services '<existing>:com.shaderlay.app.debug/com.shaderlay.app.service.OverlayService'"`
- **Capture prompt:** it ignores injected taps; press TAB, TAB, ENTER instead.
- **Test pattern:** a fake emulator image, which debug builds shade like a game:
  `adb shell am start -n com.shaderlay.app.debug/com.shaderlay.app.debug.TestPatternActivity --ei w 160 --ei h 144`
- **Broadcasts** (`adb shell am broadcast -p com.shaderlay.app.debug -a <action>`):
  - `shaderlay.debug.PRESET --es path <file>`: load a preset.
  - `shaderlay.debug.CONFIG --es json '{"output":"integer"}'`: change placement.
  - `shaderlay.debug.DOWNLOAD --es url <zip>`: install a shader library from a zip.
  - `shaderlay.debug.STATUS`: print the engine status, including per-second frame timing.
  - `shaderlay.debug.SNAPSHOT`: save the shaded frame.
  - `shaderlay.debug.SYSTEM_SCREENSHOT`: take a system screenshot with the overlay in it.
- **Screenshots:** `adb screencap` leaves the overlay out by design; use the last two broadcasts to see shaded output.
- **Frame rate:** `dumpsys SurfaceFlinger --latency 'Shaderlay#<id>'` (find the id with `--list`). Before blaming Shaderlay for a slow preset, run the same preset in RetroArch on the same device: weak GPUs can't run heavy presets at 60 fps there either.

Before opening a pull request, check on a real device:

- the overlay shows over a game, and touches reach the game;
- the game area and original resolution are detected;
- presets load, and parameters change the image;
- both screenshot paths include the shader.

Say which device and Android version you tested on.

## Style

- Kotlin: official style, 4-space indent.
- Rust: `cargo fmt`.
- UI: follow the tokens in `ui/Theme.kt`:
  - color only on data and on states that are switched on, in the chosen icon color;
  - one white primary action per screen;
  - animate every state change.
