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

The debug build includes a test pattern and adb hooks. `CLAUDE.md` lists the commands.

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
  - colour only on data;
  - one white primary action per screen;
  - animate every state change.
