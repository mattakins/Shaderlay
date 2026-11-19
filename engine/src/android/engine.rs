//! The render thread: owns the GL context, the capture reader, and the filter chain.

use anyhow::{anyhow, Context as _, Result};
use glow::HasContext;
use librashader::presets::{ShaderFeatures, ShaderPreset};
use librashader::runtime::gl::{FilterChain, FilterChainOptions, FrameOptions, GLImage};
use librashader::runtime::{FilterChainParameters, Size, Viewport};
use ndk::hardware_buffer::HardwareBufferUsage;
use ndk::media::image_reader::{AcquireResult, Image, ImageFormat, ImageReader};
use ndk::native_window::NativeWindow;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use super::egl::{Egl, EglImage, GL_TEXTURE_EXTERNAL_OES};
use super::gfx::{external_texture, Gfx, Target};
use super::probe::Detector;
use crate::detect::{Detection, Stabilizer};
use crate::layout::{output_rect, OutputMode, Rect};

/// Lines in the estimated original image when the real one can't be measured.
const ESTIMATE_LINES: i32 = 270;

/// Settings sent from the app as JSON.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Config {
    /// "auto" finds the game on screen; "full" uses the whole screen; "manual" uses `manual_rect`.
    pub area: String,
    pub manual_rect: Rect,
    /// Detect the game's original resolution and feed the shader that, instead of screen pixels.
    pub native_detect: bool,
    /// Fixed original resolution, overrides detection when set.
    pub native_override: Option<(i32, i32)>,
    pub output: OutputMode,
    /// "auto", "black" or "transparent" for screen areas outside the shaded image.
    pub background: String,
    pub threshold: u8,
    pub smooth_output: bool,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            area: "auto".into(),
            manual_rect: Rect::default(),
            native_detect: true,
            native_override: None,
            output: OutputMode::Match,
            background: "auto".into(),
            threshold: 16,
            smooth_output: false,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Status {
    pub running: bool,
    pub capture_size: (i32, i32),
    pub output_size: (i32, i32),
    pub content: Option<Rect>,
    pub native: Option<(i32, i32)>,
    /// The original size couldn't be measured and `native` is an estimate.
    pub native_estimated: bool,
    pub output_rect: Option<Rect>,
    pub preset: Option<String>,
    pub error: Option<String>,
    pub fps: f32,
    pub frame_ms: f32,
    pub paused: bool,
    /// The preset being compiled, while a compile is running.
    pub compiling: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Param {
    pub id: String,
    pub description: String,
    pub initial: f32,
    pub minimum: f32,
    pub maximum: f32,
    pub step: f32,
    pub value: f32,
}

pub enum Cmd {
    CaptureSize(i32, i32, Sender<Result<NativeWindow>>),
    Output(Option<(NativeWindow, i32, i32)>, Sender<()>),
    /// The in-app preview surface, or None to detach it.
    Preview(Option<(NativeWindow, i32, i32)>, Sender<()>),
    /// Stop using the capture (the engine keeps running for the preview).
    StopCapture,
    /// Replies with the parameters and whether the preset reads the motion sensors.
    LoadPreset(Option<PathBuf>, Sender<Result<(Vec<Param>, bool)>>),
    SetParam(String, f32),
    Config(Config),
    ResetDetection,
    Paused(bool),
    Snapshot(PathBuf, Sender<Result<()>>),
    FrameAvailable,
    Quit,
}

/// Motion readings in screen space (x right, y up, z out of the screen), updated by the app.
#[derive(Debug, Clone, Copy, Default)]
pub struct Sensors {
    pub accelerometer: [f32; 3],
    pub gyroscope: [f32; 3],
    pub accelerometer_rest: [f32; 3],
}

/// Shader features we provide uniforms for.
pub fn features() -> ShaderFeatures {
    ShaderFeatures::ORIGINAL_ASPECT_UNIFORMS
        | ShaderFeatures::FRAMETIME_UNIFORMS
        | ShaderFeatures::SENSOR_UNIFORMS
}

/// Whether any pass of `preset` reads the motion sensors.
pub fn uses_sensors(preset: &ShaderPreset) -> bool {
    preset.passes.iter().any(|p| {
        librashader::preprocess::ShaderSource::load(&p.path, preset.features).is_ok_and(|s| {
            let src = |t: &str| t.contains("Accelerometer") || t.contains("Gyroscope");
            src(&s.vertex) || src(&s.fragment)
        })
    })
}

/// What callers need to talk to the render thread. Cheap to clone, so callers never hold
/// the global engine lock while they wait for a reply.
#[derive(Clone)]
pub struct Client {
    pub tx: Sender<Cmd>,
    pub status: Arc<Mutex<Status>>,
    pub sensors: Arc<Mutex<Sensors>>,
}

impl Client {
    pub fn request<T>(&self, make: impl FnOnce(Sender<T>) -> Cmd) -> Result<T> {
        let (tx, rx) = channel();
        self.tx
            .send(make(tx))
            .map_err(|_| anyhow!("engine stopped"))?;
        // Long enough for the slowest preset compile on a low-end GPU.
        rx.recv_timeout(Duration::from_secs(120))
            .map_err(|_| anyhow!("engine timed out"))
    }
}

pub struct Handle {
    pub client: Client,
    thread: Option<std::thread::JoinHandle<()>>,
}

impl Handle {
    pub fn start() -> Result<Self> {
        let (tx, rx) = channel();
        let status = Arc::new(Mutex::new(Status::default()));
        let sensors = Arc::new(Mutex::new(Sensors::default()));
        let (ready_tx, ready_rx) = channel();
        let st = status.clone();
        let se = sensors.clone();
        let loop_tx = tx.clone();
        let thread = std::thread::Builder::new()
            .name("shaderlay-render".into())
            .spawn(move || {
                let crash_status = st.clone();
                match Engine::new(loop_tx, st, se) {
                    Ok(mut e) => {
                        let _ = ready_tx.send(Ok(()));
                        let run =
                            std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| e.run(rx)));
                        if let Err(p) = run {
                            let msg = p
                                .downcast_ref::<String>()
                                .cloned()
                                .or_else(|| p.downcast_ref::<&str>().map(|s| s.to_string()))
                                .unwrap_or_default();
                            log::error!("render thread stopped: {msg}");
                            let mut s = crash_status.lock().unwrap_or_else(|e| e.into_inner());
                            s.running = false;
                            s.error = Some(format!("The renderer stopped unexpectedly. {msg}"));
                        }
                    }
                    Err(err) => {
                        let _ = ready_tx.send(Err(err));
                    }
                }
            })?;
        ready_rx.recv()??;
        Ok(Self {
            client: Client {
                tx,
                status,
                sensors,
            },
            thread: Some(thread),
        })
    }
}

impl Drop for Handle {
    fn drop(&mut self) {
        let _ = self.client.tx.send(Cmd::Quit);
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}

struct Capture {
    reader: ImageReader,
    w: i32,
    h: i32,
    /// Imported buffers, keyed by AHardwareBuffer address.
    imports: HashMap<usize, (EglImage, glow::Texture)>,
    /// The image being sampled; released when the next one arrives.
    held: Option<Image>,
    tex: Option<glow::Texture>,
}

struct Output {
    _window: NativeWindow,
    surface: khronos_egl::Surface,
    w: i32,
    h: i32,
}

struct Engine {
    tx: Sender<Cmd>,
    status: Arc<Mutex<Status>>,
    egl: Egl,
    gl: Arc<glow::Context>,
    gfx: Gfx,
    capture: Option<Capture>,
    output: Option<Output>,
    preview: Option<Output>,
    preview_src: Option<Target>,
    preview_shaded: Option<Target>,
    preview_pixels: Vec<u8>,
    preview_frame: u32,
    chain: Option<FilterChain>,
    preset: Option<PathBuf>,
    source: Option<Target>,
    shaded: Option<Target>,
    probe: Option<Target>,
    detector: Detector,
    /// Pixel buffer for asynchronous probe readback, and its size in bytes.
    probe_pbo: Option<(glow::Buffer, i32)>,
    native_estimated: bool,
    /// A probe readback in flight: its fence and size.
    pending_probe: Option<(glow::Fence, i32, i32)>,
    config: Config,
    stabilizer: Stabilizer,
    frame_count: usize,
    /// When to look for the game next, and until when to look often (after a reset).
    next_probe: Instant,
    settle_until: Instant,
    /// Capture reader replaced by a resize; kept until the new one delivers a frame.
    retired: Option<Capture>,
    uses_sensors: bool,
    /// Whether `status.error` was set by a frame error (cleared by the next good frame).
    frame_error: bool,
    paused: bool,
    fps_window: (Instant, u32, f32),
    stats_logged: u32,
    capture_ts: Option<i64>,
    skip_frames: u32,
    detect_holdoff: Option<Instant>,
    has_frame: bool,
    sensors: Arc<Mutex<Sensors>>,
    last_frame: Instant,
}

impl Engine {
    fn new(
        tx: Sender<Cmd>,
        status: Arc<Mutex<Status>>,
        sensors: Arc<Mutex<Sensors>>,
    ) -> Result<Self> {
        let egl = Egl::new()?;
        let gl = Arc::new(egl.load_gl());
        unsafe {
            log::info!(
                "GL: {} / {}",
                gl.get_parameter_string(glow::RENDERER),
                gl.get_parameter_string(glow::VERSION)
            );
        }
        let gfx = unsafe { Gfx::new(&gl)? };
        status.lock().unwrap().running = true;
        Ok(Self {
            tx,
            status,
            egl,
            gl,
            gfx,
            capture: None,
            output: None,
            preview: None,
            preview_src: None,
            preview_shaded: None,
            preview_pixels: vec![0; crate::preview::W * crate::preview::H * 4],
            preview_frame: 0,
            chain: None,
            preset: None,
            source: None,
            shaded: None,
            probe: None,
            detector: Detector::new(),
            probe_pbo: None,
            native_estimated: false,
            pending_probe: None,
            config: Config::default(),
            stabilizer: Stabilizer::default(),
            frame_count: 0,
            next_probe: Instant::now(),
            settle_until: Instant::now(),
            retired: None,
            uses_sensors: false,
            frame_error: false,
            paused: false,
            fps_window: (Instant::now(), 0, 0.0),
            stats_logged: 0,
            capture_ts: None,
            skip_frames: 0,
            detect_holdoff: None,
            has_frame: false,
            sensors,
            last_frame: Instant::now(),
        })
    }

    /// How often to redraw when no new capture frame arrives: while a tilt shader is on
    /// screen (the game may be paused while the device moves) and while still finding the game.
    fn tick(&self) -> Option<Duration> {
        // The in-app preview animates at 30 fps.
        if self.preview_active() {
            return Some(Duration::from_millis(33));
        }
        if !self.has_frame || self.paused || self.output.is_none() {
            return None;
        }
        if self.uses_sensors && self.chain.is_some() {
            return Some(Duration::from_millis(33));
        }
        if self.config.area == "auto" && Instant::now() < self.settle_until {
            return Some(Duration::from_millis(100));
        }
        None
    }

    fn run(&mut self, rx: Receiver<Cmd>) {
        loop {
            let cmd = match self.tick() {
                Some(t) => match rx.recv_timeout(t) {
                    Ok(cmd) => cmd,
                    Err(std::sync::mpsc::RecvTimeoutError::Timeout) => {
                        self.redraw();
                        continue;
                    }
                    Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => break,
                },
                None => match rx.recv() {
                    Ok(cmd) => cmd,
                    Err(_) => break,
                },
            };
            let result = match cmd {
                Cmd::Quit => break,
                Cmd::FrameAvailable => {
                    // Collapse a backlog of frame notifications into one render.
                    let mut quit = false;
                    let mut deferred = Vec::new();
                    while let Ok(next) = rx.try_recv() {
                        match next {
                            Cmd::FrameAvailable => {}
                            Cmd::Quit => {
                                quit = true;
                                break;
                            }
                            other => deferred.push(other),
                        }
                    }
                    let r = self.on_frame();
                    for c in deferred {
                        self.handle(c);
                    }
                    if quit {
                        break;
                    }
                    r
                }
                other => {
                    self.handle(other);
                    Ok(())
                }
            };
            if let Err(e) = result {
                log::error!("frame: {e:#}");
                self.status.lock().unwrap().error = Some(format!("{e:#}"));
                self.frame_error = true;
            }
        }
        self.shutdown();
    }

    fn reset_detection(&mut self) {
        self.stabilizer.reset();
        let now = Instant::now();
        self.next_probe = now;
        self.settle_until = now + Duration::from_secs(3);
    }

    fn handle(&mut self, cmd: Cmd) {
        match cmd {
            Cmd::CaptureSize(w, h, reply) => {
                let _ = reply.send(self.set_capture(w, h));
            }
            Cmd::Output(out, reply) => {
                if let Err(e) = self.set_output(out) {
                    log::error!("output: {e:#}");
                    self.status.lock().unwrap().error = Some(format!("{e:#}"));
                }
                let _ = reply.send(());
            }
            Cmd::LoadPreset(path, reply) => {
                let r = self.load_preset(path);
                if let Err(e) = &r {
                    log::error!("preset: {e:#}");
                }
                self.status.lock().unwrap().error = r.as_ref().err().map(|e| format!("{e:#}"));
                let _ = reply.send(r);
                self.redraw();
            }
            Cmd::SetParam(id, v) => {
                if let Some(c) = &self.chain {
                    c.parameters().set_parameter_value(&id, v);
                }
                self.redraw();
            }
            Cmd::Config(c) => {
                let reset = c.area != self.config.area || c.threshold != self.config.threshold;
                self.config = c;
                if reset {
                    self.reset_detection();
                }
                self.redraw();
            }
            Cmd::ResetDetection => self.reset_detection(),
            Cmd::Paused(p) => {
                // Frames captured while the overlay was visible to capture are stale; drop a few.
                // The system's screenshot preview shows the shaded image for a few seconds;
                // keep the current game area rather than detecting that.
                if self.paused && !p {
                    self.skip_frames = 3;
                    self.detect_holdoff = Some(Instant::now() + Duration::from_secs(8));
                }
                self.paused = p;
                self.status.lock().unwrap().paused = p;
            }
            Cmd::Snapshot(path, reply) => {
                let _ = reply.send(self.snapshot(&path));
            }
            Cmd::Preview(out, reply) => {
                if let Err(e) = self.set_preview(out) {
                    log::error!("preview: {e:#}");
                }
                let _ = reply.send(());
            }
            Cmd::StopCapture => self.release_capture(),
            Cmd::FrameAvailable | Cmd::Quit => {}
        }
    }

    fn redraw(&mut self) {
        if self.preview_active() {
            if let Err(e) = self.render_preview() {
                log::error!("preview: {e:#}");
            }
            return;
        }
        if self.has_frame && !self.paused {
            if let Err(e) = self.render() {
                log::error!("redraw: {e:#}");
            }
        }
    }

    /// The preview runs only while the overlay isn't drawing: both use the same filter chain,
    /// and a chain keeps per-image history that two inputs would mix up. The app hides the
    /// overlay whenever its own screen (and so the preview) is showing.
    fn preview_active(&self) -> bool {
        self.preview.is_some() && self.output.is_none()
    }

    fn set_preview(&mut self, out: Option<(NativeWindow, i32, i32)>) -> Result<()> {
        if let Some(p) = self.preview.take() {
            self.egl.make_current(None)?;
            self.egl.destroy_surface(p.surface);
        }
        let Some((window, w, h)) = out else { return Ok(()) };
        let surface = self.egl.create_window_surface(window.ptr().as_ptr().cast())?;
        self.egl.make_current(Some(surface))?;
        let _ = self.egl.egl.swap_interval(self.egl.display, 0);
        self.preview = Some(Output { _window: window, surface, w, h });
        if self.preview_active() {
            self.render_preview()?;
        }
        Ok(())
    }

    fn render_preview(&mut self) -> Result<()> {
        use crate::preview;
        let Some(p) = self.preview.as_ref() else { return Ok(()) };
        let (pw, ph, surface) = (p.w, p.h, p.surface);
        self.egl.make_current(Some(surface))?;

        // Draw the scene and upload it bottom row first, as GL textures are stored.
        preview::draw(self.preview_frame, &mut self.preview_pixels);
        self.preview_frame = self.preview_frame.wrapping_add(1);
        let (sw, sh) = (preview::W as i32, preview::H as i32);
        Self::ensure_target(&mut self.preview_src, &self.gl, sw, sh)?;
        let row = preview::W * 4;
        let mut flipped = vec![0u8; self.preview_pixels.len()];
        for y in 0..preview::H {
            flipped[y * row..(y + 1) * row]
                .copy_from_slice(&self.preview_pixels[(preview::H - 1 - y) * row..(preview::H - y) * row]);
        }
        let src = self.preview_src.as_ref().unwrap();
        unsafe {
            self.gl.bind_texture(glow::TEXTURE_2D, Some(src.tex));
            self.gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 1);
            self.gl.tex_sub_image_2d(
                glow::TEXTURE_2D,
                0,
                0,
                0,
                sw,
                sh,
                glow::RGBA,
                glow::UNSIGNED_BYTE,
                glow::PixelUnpackData::Slice(Some(&flipped)),
            );
        }

        // A whole-number scale when it nearly fills the view, so pixels stay even; otherwise
        // scale to fit, so the preview uses all the room it's given.
        let dst = output_rect(OutputMode::Integer, pw, ph, Rect::default(), (sw, sh));
        let dst = if dst.w > pw || dst.h > ph || (dst.w * 10 < pw * 9 && dst.h * 10 < ph * 9) {
            output_rect(OutputMode::Fit, pw, ph, Rect::new(0, 0, sw, sh), (sw, sh))
        } else {
            dst
        };

        let shown = if let Some(chain) = self.chain.as_mut() {
            Self::ensure_target(&mut self.preview_shaded, &self.gl, dst.w.max(1), dst.h.max(1))?;
            let shaded = self.preview_shaded.as_ref().unwrap();
            let src = self.preview_src.as_ref().unwrap();
            let input = GLImage {
                handle: Some(src.tex),
                format: glow::RGBA8,
                size: Size::new(sw as u32, sh as u32),
            };
            let output = GLImage {
                handle: Some(shaded.tex),
                format: glow::RGBA8,
                size: Size::new(shaded.w as u32, shaded.h as u32),
            };
            let viewport = Viewport::new_render_target_sized_origin(&output, None).map_err(|e| anyhow!("{e:?}"))?;
            let s = *self.sensors.lock().unwrap();
            let options = FrameOptions {
                gyroscope: s.gyroscope,
                accelerometer: s.accelerometer,
                accelerometer_rest: s.accelerometer_rest,
                frametime_delta: 33,
                frames_per_second: 30.0,
                ..FrameOptions::default()
            };
            unsafe {
                chain
                    .frame(&input, &viewport, self.preview_frame as usize, Some(&options))
                    .map_err(|e| anyhow!("{e}"))?;
            }
            shaded.tex
        } else {
            self.preview_src.as_ref().unwrap().tex
        };
        unsafe {
            self.gfx.composite(&self.gl, Some(shown), (pw, ph), dst, [0.0, 0.0, 0.0, 1.0], false);
        }
        self.egl.swap(surface)
    }

    fn set_capture(&mut self, w: i32, h: i32) -> Result<NativeWindow> {
        // The virtual display still targets the old reader until the app points it at the
        // new one; keep the old one alive until the new one delivers a frame.
        if let Some(old) = self.capture.take() {
            self.retire(old);
        }
        self.has_frame = false;
        let usage = HardwareBufferUsage::GPU_SAMPLED_IMAGE;
        let mut reader = ImageReader::new_with_usage(w, h, ImageFormat::RGBA_8888, usage, 4)
            .context("AImageReader_newWithUsage")?;
        let tx = self.tx.clone();
        reader
            .set_image_listener(Box::new(move |_| {
                let _ = tx.send(Cmd::FrameAvailable);
            }))
            .context("set_image_listener")?;
        let window = reader.window().context("AImageReader_getWindow")?;
        self.capture = Some(Capture {
            reader,
            w,
            h,
            imports: HashMap::new(),
            held: None,
            tex: None,
        });
        self.reset_detection();
        self.status.lock().unwrap().capture_size = (w, h);
        log::info!("capture {w}x{h}");
        Ok(window)
    }

    fn retire(&mut self, old: Capture) {
        if let Some(prev) = self.retired.replace(old) {
            self.free_capture(prev);
        }
    }

    fn free_capture(&mut self, mut c: Capture) {
        c.held = None;
        unsafe {
            for (_, (img, tex)) in c.imports.drain() {
                self.gl.delete_texture(tex);
                self.egl.destroy_image(img);
            }
        }
    }

    fn release_capture(&mut self) {
        if let Some(c) = self.capture.take() {
            self.free_capture(c);
        }
        if let Some(c) = self.retired.take() {
            self.free_capture(c);
        }
        self.has_frame = false;
    }

    fn set_output(&mut self, out: Option<(NativeWindow, i32, i32)>) -> Result<()> {
        if let Some(o) = self.output.take() {
            self.egl.make_current(None)?;
            self.egl.destroy_surface(o.surface);
        }
        let Some((window, w, h)) = out else {
            self.status.lock().unwrap().output_size = (0, 0);
            return Ok(());
        };
        let surface = self
            .egl
            .create_window_surface(window.ptr().as_ptr().cast())?;
        self.egl.make_current(Some(surface))?;
        let _ = self.egl.egl.swap_interval(self.egl.display, 0);
        self.output = Some(Output {
            _window: window,
            surface,
            w,
            h,
        });
        self.status.lock().unwrap().output_size = (w, h);
        log::info!("output {w}x{h}");
        // Start transparent until a frame arrives.
        unsafe {
            self.gfx
                .composite(&self.gl, None, (w, h), Rect::default(), [0.0; 4], false);
        }
        self.egl.swap(surface)?;
        self.redraw();
        Ok(())
    }

    fn load_preset(&mut self, path: Option<PathBuf>) -> Result<(Vec<Param>, bool)> {
        self.chain = None;
        self.preset = None;
        self.uses_sensors = false;
        self.status.lock().unwrap().preset = None;
        let Some(path) = path else {
            return Ok((Vec::new(), false));
        };

        let preset = ShaderPreset::try_parse(&path, features())
            .with_context(|| format!("parse {}", path.display()))?;
        let sensors = uses_sensors(&preset);

        // Compiling can take seconds and nothing else renders meanwhile. Show the game
        // unshaded rather than freezing the last shaded frame over it.
        self.status.lock().unwrap().compiling = Some(path.display().to_string());
        if let Some(o) = &self.output {
            let (s, w, h) = (o.surface, o.w, o.h);
            if self.egl.make_current(Some(s)).is_ok() {
                unsafe {
                    self.gfx
                        .composite(&self.gl, None, (w, h), Rect::default(), [0.0; 4], false)
                };
                let _ = self.egl.swap(s);
            }
        }
        let result = self.compile(&path, preset, sensors);
        self.status.lock().unwrap().compiling = None;
        result
    }

    fn compile(
        &mut self,
        path: &std::path::Path,
        preset: ShaderPreset,
        sensors: bool,
    ) -> Result<(Vec<Param>, bool)> {
        let meta: Vec<_> = librashader::presets::get_parameter_meta(&preset)
            .context("read parameters")?
            .collect();

        let mut last_err = None;
        for glsl_version in [300u16, 310, 320] {
            let options = FilterChainOptions {
                glsl_version,
                use_dsa: false,
                force_no_mipmaps: false,
                disable_cache: false,
            };
            let p = preset.clone();
            match unsafe { FilterChain::load_from_preset(p, self.gl.clone(), Some(&options)) } {
                Ok(chain) => {
                    log::info!("loaded {} with GLSL {glsl_version} ES", path.display());
                    self.chain = Some(chain);
                    last_err = None;
                    break;
                }
                Err(e) => {
                    log::warn!("GLSL {glsl_version} ES failed: {e:?}");
                    last_err = Some(e);
                }
            }
        }
        if let Some(e) = last_err {
            return Err(anyhow!("{e}"));
        }
        let chain = self.chain.as_ref().unwrap();
        let values = chain.parameters().parameters();
        let mut params: Vec<Param> = meta
            .into_iter()
            .map(|m| Param {
                value: values.get(&m.id).copied().unwrap_or(m.initial),
                id: m.id.to_string(),
                description: m.description,
                initial: m.initial,
                minimum: m.minimum,
                maximum: m.maximum,
                step: m.step,
            })
            .collect();
        params.sort_by(|a, b| a.id.cmp(&b.id));
        self.preset = Some(path.to_path_buf());
        self.uses_sensors = sensors;
        self.status.lock().unwrap().preset = Some(path.display().to_string());
        Ok((params, sensors))
    }

    fn on_frame(&mut self) -> Result<()> {
        let Some(cap) = self.capture.as_mut() else {
            return Ok(());
        };
        let image = match cap.reader.acquire_latest_image() {
            Ok(AcquireResult::Image(img)) => img,
            Ok(_) => return Ok(()),
            Err(e) => return Err(anyhow!("acquire: {e:?}")),
        };
        if self.paused || self.skip_frames > 0 {
            // Keep the producer flowing but leave the screen frozen.
            self.skip_frames = self
                .skip_frames
                .saturating_sub(if self.paused { 0 } else { 1 });
            return Ok(());
        }
        let hb = image
            .hardware_buffer()
            .context("AImage_getHardwareBuffer")?;
        let key = hb.as_ptr() as usize;
        if !cap.imports.contains_key(&key) {
            let img = self.egl.import(hb.as_ptr() as *const _)?;
            let tex = unsafe { external_texture(&self.gl)? };
            cap.imports.insert(key, (img, tex));
            log::info!("imported capture buffer #{}", cap.imports.len());
        }
        let (img, tex) = &cap.imports[&key];
        // Re-attach every frame: some drivers only pick up new buffer contents on rebind.
        unsafe { self.gl.bind_texture(GL_TEXTURE_EXTERNAL_OES, Some(*tex)) };
        self.egl.bind_image(img);
        cap.tex = Some(*tex);
        self.capture_ts = image.timestamp().ok();
        cap.held = Some(image);
        self.has_frame = true;
        // The new reader works; the one it replaced can go.
        if let Some(old) = self.retired.take() {
            self.free_capture(old);
        }
        self.render()
    }

    /// Where the game is on the captured screen and its original resolution.
    fn game_area(&mut self) -> Result<(Rect, (i32, i32))> {
        let cap = self.capture.as_ref().unwrap();
        let (cw, ch) = (cap.w, cap.h);
        let full = Rect::new(0, 0, cw, ch);
        let detected = match self.config.area.as_str() {
            "full" => None,
            "manual" if !self.config.manual_rect.is_empty() => {
                return Ok(self.with_native(self.config.manual_rect.clamp_to(cw, ch), None));
            }
            _ => {
                let now = Instant::now();
                let held = self.detect_holdoff.is_some_and(|t| now < t);
                // A readback started on an earlier frame: use it once the GPU has finished it.
                if let Some(d) = self.poll_probe() {
                    if self.stabilizer.push(d) {
                        log::info!("game area {:?}", self.stabilizer.current());
                    }
                }
                if now >= self.next_probe && !held && self.pending_probe.is_none() && self.detector.idle() {
                    // Look often until the game is found, then twice a second.
                    let settling = now < self.settle_until || self.stabilizer.current().is_none();
                    self.next_probe = now + Duration::from_millis(if settling { 150 } else { 500 });
                    self.start_probe()?;
                }
                self.stabilizer.current()
            }
        };
        let rect = detected.map(|d| d.rect).unwrap_or(full);
        Ok(self.with_native(rect, detected))
    }

    fn with_native(&mut self, rect: Rect, d: Option<Detection>) -> (Rect, (i32, i32)) {
        self.native_estimated = false;
        let native = match (self.config.native_override, self.config.native_detect, d) {
            (Some(n), _, _) => n,
            (None, true, Some(Detection { native: Some(n), .. })) if n.0 < rect.w || n.1 < rect.h => n,
            (None, true, _) => {
                // The original resolution couldn't be measured (menus, apps, smoothly scaled
                // games). Retro shaders draw their scanlines and LCD grids per input pixel, so
                // at full screen resolution they're invisible and very expensive. Use a
                // retro-sized estimate instead: a whole-number downscale to about 270 lines.
                self.native_estimated = true;
                let k = ((rect.h as f32 / ESTIMATE_LINES as f32).round() as i32).max(1);
                (rect.w / k, rect.h / k)
            }
            _ => (rect.w, rect.h),
        };
        // Keep render targets within what any GLES 3 GPU supports.
        (rect, (native.0.clamp(1, 4096), native.1.clamp(1, 4096)))
    }

    /// Read the full capture back and look for the game's image.
    /// Copy the capture into a pixel buffer without waiting for the GPU. A synchronous
    /// readback of the whole screen stalled the GPU and stuttered every app twice a second.
    fn start_probe(&mut self) -> Result<()> {
        let cap = self.capture.as_ref().unwrap();
        let (w, h, tex) = (cap.w, cap.h, cap.tex.unwrap());
        if self.probe.as_ref().map(|p| (p.w, p.h)) != Some((w, h)) {
            if let Some(p) = self.probe.take() {
                unsafe { p.delete(&self.gl) };
            }
            self.probe = Some(unsafe { Target::new(&self.gl, w, h)? });
        }
        let bytes = w * h * 4;
        unsafe {
            let gl = &self.gl;
            let pbo = match self.probe_pbo {
                Some((b, size)) if size == bytes => b,
                other => {
                    if let Some((b, _)) = other {
                        gl.delete_buffer(b);
                    }
                    let b = gl.create_buffer().map_err(|e| anyhow!(e))?;
                    gl.bind_buffer(glow::PIXEL_PACK_BUFFER, Some(b));
                    gl.buffer_data_size(glow::PIXEL_PACK_BUFFER, bytes, glow::STREAM_READ);
                    gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
                    self.probe_pbo = Some((b, bytes));
                    b
                }
            };
            let probe = self.probe.as_ref().unwrap();
            // A negative height draws the capture upside down, so the readback (which
            // starts at the bottom row) comes out top-down without a CPU flip.
            self.gfx.crop(gl, tex, [0.0, 1.0, 1.0, -1.0], probe);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(probe.fbo));
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, Some(pbo));
            gl.pixel_store_i32(glow::PACK_ALIGNMENT, 1);
            gl.read_pixels(0, 0, w, h, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelPackData::BufferOffset(0));
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, None);
            let fence = gl.fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0).map_err(|e| anyhow!(e))?;
            self.pending_probe = Some((fence, w, h));
        }
        Ok(())
    }

    /// Advance the probe without waiting: hand a finished readback to the detection thread,
    /// release the buffer once it's copied, and return a finished detection.
    fn poll_probe(&mut self) -> Option<Option<Detection>> {
        let (pbo, bytes) = self.probe_pbo?;
        let p = self.detector.poll();
        if p.released {
            unsafe { self.unmap_probe(pbo) };
        }
        if p.result.is_some() {
            return p.result;
        }
        let (fence, w, h) = self.pending_probe?;
        unsafe {
            let gl = &self.gl;
            let state = gl.client_wait_sync(fence, 0, 0);
            if state != glow::ALREADY_SIGNALED && state != glow::CONDITION_SATISFIED {
                return None;
            }
            gl.delete_sync(fence);
            self.pending_probe = None;
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, Some(pbo));
            let ptr = gl.map_buffer_range(glow::PIXEL_PACK_BUFFER, 0, bytes, glow::MAP_READ_BIT);
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
            if ptr.is_null() {
                return None;
            }
            let threshold = self.config.threshold;
            if !self.detector.submit(ptr, bytes as usize, w as usize, h as usize, threshold) {
                self.unmap_probe(pbo);
            }
        }
        None
    }

    unsafe fn unmap_probe(&self, pbo: glow::Buffer) {
        self.gl.bind_buffer(glow::PIXEL_PACK_BUFFER, Some(pbo));
        self.gl.unmap_buffer(glow::PIXEL_PACK_BUFFER);
        self.gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
    }

    fn ensure_target(slot: &mut Option<Target>, gl: &glow::Context, w: i32, h: i32) -> Result<()> {
        if slot.as_ref().map(|t| (t.w, t.h)) != Some((w, h)) {
            if let Some(t) = slot.take() {
                unsafe { t.delete(gl) };
            }
            *slot = Some(unsafe { Target::new(gl, w, h)? });
        }
        Ok(())
    }

    fn render(&mut self) -> Result<()> {
        let started = Instant::now();
        let Some(out) = self.output.as_ref() else {
            return Ok(());
        };
        let (ow, oh, surface) = (out.w, out.h, out.surface);
        let Some(tex) = self.capture.as_ref().and_then(|c| c.tex) else {
            return Ok(());
        };
        let (cw, ch) = {
            let c = self.capture.as_ref().unwrap();
            (c.w, c.h)
        };

        self.egl.make_current(Some(surface))?;
        let (area, native) = self.game_area()?;
        let (nw, nh) = (native.0.max(1), native.1.max(1));

        // Capture and overlay can differ in size (e.g. mid-rotation); map between them.
        let sx = ow as f32 / cw as f32;
        let sy = oh as f32 / ch as f32;
        let content_on_screen = Rect::new(
            (area.x as f32 * sx).round() as i32,
            (area.y as f32 * sy).round() as i32,
            (area.w as f32 * sx).round() as i32,
            (area.h as f32 * sy).round() as i32,
        );
        let dst = output_rect(self.config.output, ow, oh, content_on_screen, (nw, nh));

        Self::ensure_target(&mut self.source, &self.gl, nw, nh)?;
        let crop = [
            area.x as f32 / cw as f32,
            area.y as f32 / ch as f32,
            area.w as f32 / cw as f32,
            area.h as f32 / ch as f32,
        ];
        unsafe {
            self.gfx
                .crop(&self.gl, tex, crop, self.source.as_ref().unwrap());
        }

        let background = match self.config.background.as_str() {
            "black" => [0.0, 0.0, 0.0, 1.0],
            "transparent" => [0.0; 4],
            _ if self.config.output == OutputMode::Match => [0.0; 4],
            _ => [0.0, 0.0, 0.0, 1.0],
        };

        let shown = if let Some(chain) = self.chain.as_mut() {
            Self::ensure_target(&mut self.shaded, &self.gl, dst.w.max(1), dst.h.max(1))?;
            let shaded = self.shaded.as_ref().unwrap();
            let src = self.source.as_ref().unwrap();
            let input = GLImage {
                handle: Some(src.tex),
                format: glow::RGBA8,
                size: Size::new(src.w as u32, src.h as u32),
            };
            let output = GLImage {
                handle: Some(shaded.tex),
                format: glow::RGBA8,
                size: Size::new(shaded.w as u32, shaded.h as u32),
            };
            let viewport = Viewport::new_render_target_sized_origin(&output, None)
                .map_err(|e| anyhow!("{e:?}"))?;
            self.frame_count += 1;
            let now = Instant::now();
            let delta_ms = now.duration_since(self.last_frame).as_millis().min(1000) as u32;
            self.last_frame = now;
            let s = *self.sensors.lock().unwrap();
            let options = FrameOptions {
                gyroscope: s.gyroscope,
                accelerometer: s.accelerometer,
                accelerometer_rest: s.accelerometer_rest,
                frametime_delta: delta_ms,
                frames_per_second: 60.0,
                ..FrameOptions::default()
            };
            unsafe {
                chain
                    .frame(&input, &viewport, self.frame_count, Some(&options))
                    .map_err(|e| anyhow!("{e}"))?;
            }
            Some(shaded.tex)
        } else {
            Some(self.source.as_ref().unwrap().tex)
        };

        unsafe {
            self.gfx.composite(
                &self.gl,
                shown,
                (ow, oh),
                dst,
                background,
                self.config.smooth_output,
            );
        }
        self.egl.swap(surface)?;
        // Time from the frame being composed into the capture to our frame being queued.
        let capture_ms = self
            .capture_ts
            .map(|ts| (monotonic_ns() - ts) as f32 / 1e6)
            .unwrap_or(0.0);

        let (t0, n, fps) = &mut self.fps_window;
        *n += 1;
        if t0.elapsed() >= Duration::from_secs(1) {
            *fps = *n as f32 / t0.elapsed().as_secs_f32();
            self.stats_logged += 1;
            if self.stats_logged % 5 == 0 {
                log::info!(
                    "{:.1} fps, {:.2} ms/frame, capture-to-queue {:.1} ms, {}x{} -> {}x{}",
                    *fps,
                    started.elapsed().as_secs_f32() * 1000.0,
                    capture_ms,
                    nw,
                    nh,
                    dst.w,
                    dst.h
                );
            }
            *t0 = Instant::now();
            *n = 0;
        }
        let mut st = self.status.lock().unwrap();
        if self.frame_error {
            st.error = None;
            self.frame_error = false;
        }
        st.content = Some(area);
        st.native = Some((nw, nh));
        st.native_estimated = self.native_estimated;
        st.output_rect = Some(dst);
        st.fps = *fps;
        st.frame_ms = started.elapsed().as_secs_f32() * 1000.0;
        Ok(())
    }

    fn snapshot(&mut self, path: &std::path::Path) -> Result<()> {
        let target = if self.chain.is_some() {
            &self.shaded
        } else {
            &self.source
        };
        let t = target
            .as_ref()
            .ok_or_else(|| anyhow!("nothing rendered yet"))?;
        if let Some(o) = &self.output {
            self.egl.make_current(Some(o.surface))?;
        }
        let data = unsafe { t.read_top_down(&self.gl) };
        let file = std::fs::File::create(path)?;
        let mut enc = png::Encoder::new(std::io::BufWriter::new(file), t.w as u32, t.h as u32);
        enc.set_color(png::ColorType::Rgba);
        enc.set_depth(png::BitDepth::Eight);
        let mut w = enc.write_header()?;
        // Force opaque alpha.
        let mut data = data;
        for px in data.chunks_exact_mut(4) {
            px[3] = 255;
        }
        w.write_image_data(&data)?;
        Ok(())
    }

    fn shutdown(&mut self) {
        self.chain = None;
        let _ = self.set_output(None);
        let _ = self.set_preview(None);
        unsafe {
            for t in [self.preview_src.take(), self.preview_shaded.take()].into_iter().flatten() {
                t.delete(&self.gl);
            }
        }
        self.release_capture();
        unsafe {
            for t in [self.source.take(), self.shaded.take(), self.probe.take()]
                .into_iter()
                .flatten()
            {
                t.delete(&self.gl);
            }
            self.gfx.delete(&self.gl);
            if let Some((fence, _, _)) = self.pending_probe.take() {
                self.gl.delete_sync(fence);
            }
            if let Some((b, _)) = self.probe_pbo.take() {
                if self.detector.finish() {
                    self.unmap_probe(b);
                }
                self.gl.delete_buffer(b);
            }
        }
        self.status.lock().unwrap().running = false;
    }
}

/// CLOCK_MONOTONIC in nanoseconds, the clock AImage timestamps use.
fn monotonic_ns() -> i64 {
    let mut ts = libc::timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    unsafe { libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut ts) };
    ts.tv_sec * 1_000_000_000 + ts.tv_nsec
}
