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
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use super::egl::{Egl, EglImage, GL_TEXTURE_EXTERNAL_OES};
use super::gfx::{external_texture, Gfx, Target};
use super::probe::{Detector, Finding};
use crate::detect::{Detection, Stabilizer};
use crate::layout::{output_rect, OutputMode, Rect};

/// Lines in the estimated original image when the real one can't be measured.
const ESTIMATE_LINES: i32 = 270;

/// How many frames a probe readback is spread over.
const PROBE_STRIPS: i32 = 8;

/// Probes in a row that must agree before shading pauses for, or resumes after, a screen
/// turned the other way.
const ROTATION_PROBES: u32 = 3;

/// A probe copy being read back: the fence for its draw (until done) and the next row.
struct ProbeRead {
    drawn: Option<glow::Fence>,
    w: i32,
    h: i32,
    row: i32,
}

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
    /// Whether the loaded preset reads the motion sensors; for a caller whose load request
    /// timed out and learns the outcome from the status instead.
    pub uses_sensors: bool,
    pub error: Option<String>,
    pub fps: f32,
    pub frame_ms: f32,
    pub paused: bool,
    /// The preset being compiled, while a compile is running.
    pub compiling: Option<String>,
    /// Frame timing over the last full second.
    pub timing: Timing,
    /// The screen shows a different rotation than Android reports; shading is paused.
    pub rotation_mismatch: bool,
}

/// Frame timing over one second, for finding where frames are lost.
#[derive(Debug, Clone, Copy, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Timing {
    /// Frames the screen capture delivered.
    pub captured: u32,
    /// Frames drawn to the overlay.
    pub drawn: u32,
    /// Drawn frames whose GPU work was still running when the next frame started.
    pub gpu_behind: u32,
    /// CPU time to record a frame, before the swap: average and worst.
    pub cpu_ms: f32,
    pub cpu_ms_max: f32,
    /// Worst time spent in the buffer swap.
    pub swap_ms_max: f32,
    /// From the frame entering the capture to our frame being queued: average and worst.
    pub latency_ms: f32,
    pub latency_ms_max: f32,
    /// Longest wait between two drawn frames.
    pub gap_ms_max: f32,
    /// Game-area probes started, and the worst time one frame spent on probing.
    pub probes: u32,
    pub probe_ms_max: f32,
    /// Worst time to start a probe's readback, and to map a finished one.
    pub probe_read_ms_max: f32,
    pub probe_map_ms_max: f32,
}

/// Running sums behind [`Timing`].
#[derive(Default)]
struct TimingSums {
    drawn: u32,
    gpu_behind: u32,
    cpu_ms: f32,
    cpu_ms_max: f32,
    swap_ms_max: f32,
    latency_ms: f32,
    latency_ms_max: f32,
    gap_ms_max: f32,
    probes: u32,
    probe_ms_max: f32,
    probe_read_ms_max: f32,
    probe_map_ms_max: f32,
}

impl TimingSums {
    fn finish(&self, captured: u32) -> Timing {
        let n = self.drawn.max(1) as f32;
        Timing {
            captured,
            drawn: self.drawn,
            gpu_behind: self.gpu_behind,
            cpu_ms: self.cpu_ms / n,
            cpu_ms_max: self.cpu_ms_max,
            swap_ms_max: self.swap_ms_max,
            latency_ms: self.latency_ms / n,
            latency_ms_max: self.latency_ms_max,
            gap_ms_max: self.gap_ms_max,
            probes: self.probes,
            probe_ms_max: self.probe_ms_max,
            probe_read_ms_max: self.probe_read_ms_max,
            probe_map_ms_max: self.probe_map_ms_max,
        }
    }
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
    /// Whether the render thread is still running; false once it has caught a panic and ended.
    pub fn alive(&self) -> bool {
        self.thread.as_ref().is_some_and(|t| !t.is_finished())
    }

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
    /// Before `egl`: fields drop in order, and if the render thread panics the detector's
    /// worker must stop reading mapped GL memory before the context goes away.
    detector: Detector,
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
    /// Pixel buffer for asynchronous probe readback, and its size in bytes.
    probe_pbo: Option<(glow::Buffer, i32)>,
    native_estimated: bool,
    /// A probe readback in flight: its fence and size.
    pending_probe: Option<(glow::Fence, i32, i32)>,
    /// A probe copy being read back strip by strip.
    probe_read: Option<ProbeRead>,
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
    /// Frames delivered by the capture since the last timing window, counted on its thread.
    captured: Arc<AtomicU32>,
    timing: TimingSums,
    /// Signals when the last drawn frame's GPU work is done.
    frame_fence: Option<glow::Fence>,
    last_drawn: Option<Instant>,
    /// Probes in a row that saw, or didn't see, the screen turned the other way.
    rotation_seen: u32,
    rotation_clear: u32,
    rotation_mismatch: bool,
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
            probe_read: None,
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
            captured: Arc::new(AtomicU32::new(0)),
            timing: TimingSums::default(),
            frame_fence: None,
            last_drawn: None,
            rotation_seen: 0,
            rotation_clear: 0,
            rotation_mismatch: false,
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
        // When the next timed redraw is due. A deadline rather than a fresh timeout per wait, so
        // a stream of commands (capture frames while the preview shows) can't hold it off.
        let mut due: Option<Instant> = None;
        loop {
            let cmd = match self.tick() {
                Some(t) => {
                    let now = Instant::now();
                    let at = *due.get_or_insert(now + t);
                    if at <= now {
                        due = None;
                        self.redraw();
                        continue;
                    }
                    match rx.recv_timeout(at - now) {
                        Ok(cmd) => cmd,
                        Err(std::sync::mpsc::RecvTimeoutError::Timeout) => {
                            due = None;
                            self.redraw();
                            continue;
                        }
                        Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => break,
                    }
                }
                None => {
                    due = None;
                    match rx.recv() {
                        Ok(cmd) => cmd,
                        Err(_) => break,
                    }
                }
            };
            // A capture frame redraws the overlay itself; only the preview keeps its own clock.
            if matches!(cmd, Cmd::FrameAvailable) && !self.preview_active() {
                due = None;
            }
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
        // Only probes clear a rotation mismatch, so start over with detection: in another app,
        // or with a fixed area where nothing probes, a stale one would blank the overlay for good.
        self.clear_rotation();
    }

    fn clear_rotation(&mut self) {
        self.rotation_seen = 0;
        self.rotation_clear = 0;
        if self.rotation_mismatch {
            self.rotation_mismatch = false;
            self.status.lock().unwrap().rotation_mismatch = false;
        }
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
                    // Cleared by the next good frame, so a passing failure doesn't stick.
                    self.frame_error = true;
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
                    self.status.lock().unwrap().error = Some(format!("{e:#}"));
                    self.frame_error = true;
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

        // The preview fills the room it's given. Shaders draw their grids and scanlines per
        // input pixel, so they're shaded at the largest whole-number scale (pixels stay even;
        // at a fractional one an LCD grid turns into rainbow moiré), then smoothly scaled the
        // last step to fill the view.
        let dst = output_rect(OutputMode::Fit, pw, ph, Rect::new(0, 0, sw, sh), (sw, sh));
        let whole = output_rect(OutputMode::Integer, pw, ph, Rect::default(), (sw, sh));
        let shade = if whole.w >= sw * 2 && whole.w <= dst.w && whole.h <= dst.h { whole } else { dst };
        let smooth = (shade.w, shade.h) != (dst.w, dst.h);

        let shown = if let Some(chain) = self.chain.as_mut() {
            Self::ensure_target(&mut self.preview_shaded, &self.gl, shade.w.max(1), shade.h.max(1))?;
            let shaded = self.preview_shaded.as_ref().unwrap();
            let src = self.preview_src.as_ref().unwrap();
            Self::shade(chain, &self.sensors, src, shaded, self.preview_frame as usize, 33, 30.0)?;
            shaded.tex
        } else {
            self.preview_src.as_ref().unwrap().tex
        };
        unsafe {
            // Unshaded, the test scene is scaled straight to fit, kept sharp.
            let smooth = smooth && self.chain.is_some();
            self.gfx.composite(&self.gl, Some(shown), (pw, ph), dst, [0.0, 0.0, 0.0, 1.0], smooth);
        }
        self.egl.swap(surface)?;
        if self.frame_error {
            self.status.lock().unwrap().error = None;
            self.frame_error = false;
        }
        Ok(())
    }

    /// Runs the filter chain from `src` into `dst`, for the overlay and the preview alike.
    fn shade(
        chain: &mut FilterChain,
        sensors: &Mutex<Sensors>,
        src: &Target,
        dst: &Target,
        frame: usize,
        delta_ms: u32,
        fps: f32,
    ) -> Result<()> {
        let image = |t: &Target| GLImage {
            handle: Some(t.tex),
            format: glow::RGBA8,
            size: Size::new(t.w as u32, t.h as u32),
        };
        let (input, output) = (image(src), image(dst));
        let viewport = Viewport::new_render_target_sized_origin(&output, None).map_err(|e| anyhow!("{e:?}"))?;
        let s = *sensors.lock().unwrap();
        let options = FrameOptions {
            gyroscope: s.gyroscope,
            accelerometer: s.accelerometer,
            accelerometer_rest: s.accelerometer_rest,
            frametime_delta: delta_ms,
            frames_per_second: fps,
            ..FrameOptions::default()
        };
        unsafe {
            chain
                .frame(&input, &viewport, frame, Some(&options))
                .map_err(|e| anyhow!("{e}"))?;
        }
        Ok(())
    }

    fn set_capture(&mut self, w: i32, h: i32) -> Result<NativeWindow> {
        // The new reader comes first: if it can't be made, the current one keeps capturing.
        let usage = HardwareBufferUsage::GPU_SAMPLED_IMAGE;
        let mut reader = ImageReader::new_with_usage(w, h, ImageFormat::RGBA_8888, usage, 4)
            .context("AImageReader_newWithUsage")?;
        let tx = self.tx.clone();
        let captured = Arc::clone(&self.captured);
        reader
            .set_image_listener(Box::new(move |_| {
                captured.fetch_add(1, Ordering::Relaxed);
                let _ = tx.send(Cmd::FrameAvailable);
            }))
            .context("set_image_listener")?;
        let window = reader.window().context("AImageReader_getWindow")?;
        // The virtual display still targets the old reader until the app points it at the
        // new one; keep the old one alive until the new one delivers a frame.
        if let Some(old) = self.capture.take() {
            self.retire(old);
        }
        self.has_frame = false;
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
        {
            let mut st = self.status.lock().unwrap();
            st.preset = None;
            st.uses_sensors = false;
        }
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
        {
            let mut st = self.status.lock().unwrap();
            st.preset = Some(path.display().to_string());
            st.uses_sensors = sensors;
        }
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

    /// Pause shading while the capture shows the screen turned the other way, since the
    /// overlay can't line up with it. A portrait app boxed on a landscape screen looks alike,
    /// so only count probes where no game was measured, and need a few in a row either way.
    fn track_rotation(&mut self, found: &Finding) {
        let turned = found.rotated && !found.detection.is_some_and(|d| d.is_known());
        if turned {
            self.rotation_seen = (self.rotation_seen + 1).min(ROTATION_PROBES);
            self.rotation_clear = 0;
        } else {
            self.rotation_clear = (self.rotation_clear + 1).min(ROTATION_PROBES);
            self.rotation_seen = 0;
        }
        let was = self.rotation_mismatch;
        if !was && self.rotation_seen >= ROTATION_PROBES {
            self.rotation_mismatch = true;
        } else if was && self.rotation_clear >= ROTATION_PROBES {
            self.rotation_mismatch = false;
        }
        if self.rotation_mismatch != was {
            log::warn!("screen rotation out of sync: {}", self.rotation_mismatch);
            self.status.lock().unwrap().rotation_mismatch = self.rotation_mismatch;
        }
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
                if let Some(found) = self.poll_probe() {
                    self.track_rotation(&found);
                    if self.stabilizer.push(found.detection) {
                        log::info!("game area {:?}", self.stabilizer.current());
                    }
                }
                // A probe copy drawn on an earlier frame: read it back once the GPU has drawn it.
                let t = Instant::now();
                if self.read_probe()? {
                    let ms = t.elapsed().as_secs_f32() * 1000.0;
                    self.timing.probe_read_ms_max = self.timing.probe_read_ms_max.max(ms);
                }
                let idle = self.probe_read.is_none() && self.pending_probe.is_none();
                if now >= self.next_probe && !held && idle && self.detector.idle() {
                    // Look often until the game is found, then twice a second.
                    let settling = now < self.settle_until || self.stabilizer.current().is_none();
                    self.next_probe = now + Duration::from_millis(if settling { 150 } else { 500 });
                    self.draw_probe()?;
                    self.timing.probes += 1;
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

    /// Copy the full capture into the probe target, to look for the game's image. The
    /// readback waits for a later frame: started right after this draw, it made the
    /// driver finish all queued GPU work first and stalled a frame for 15-20 ms.
    fn draw_probe(&mut self) -> Result<()> {
        let cap = self.capture.as_ref().unwrap();
        let (w, h, tex) = (cap.w, cap.h, cap.tex.unwrap());
        if self.probe.as_ref().map(|p| (p.w, p.h)) != Some((w, h)) {
            if let Some(p) = self.probe.take() {
                unsafe { p.delete(&self.gl) };
            }
            self.probe = Some(unsafe { Target::new(&self.gl, w, h)? });
        }
        unsafe {
            let gl = &self.gl;
            // A negative height draws the capture upside down, so the readback (which
            // starts at the bottom row) comes out top-down without a CPU flip.
            self.gfx.crop(gl, tex, [0.0, 1.0, 1.0, -1.0], self.probe.as_ref().unwrap());
            let fence = gl.fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0).map_err(|e| anyhow!(e))?;
            self.probe_read = Some(ProbeRead { drawn: Some(fence), w, h, row: 0 });
        }
        Ok(())
    }

    /// Once the probe copy is drawn, read the next strip of it into a pixel buffer, and fence
    /// the buffer after the last strip. The driver copies a readback on the CPU, so the whole
    /// screen at once (5 MB) took 13-22 ms and cost a frame; a strip per frame stays small.
    /// Returns whether a strip was read.
    fn read_probe(&mut self) -> Result<bool> {
        let Some(mut read) = self.probe_read.take() else {
            return Ok(false);
        };
        let (w, h) = (read.w, read.h);
        if let Some(fence) = read.drawn {
            unsafe {
                let state = self.gl.client_wait_sync(fence, 0, 0);
                if state != glow::ALREADY_SIGNALED && state != glow::CONDITION_SATISFIED {
                    self.probe_read = Some(read);
                    return Ok(false);
                }
                self.gl.delete_sync(fence);
            }
            read.drawn = None;
        }
        if self.probe.as_ref().map(|p| (p.w, p.h)) != Some((w, h)) {
            return Ok(false);
        }
        let bytes = w * h * 4;
        let rows = (h + PROBE_STRIPS - 1) / PROBE_STRIPS;
        let (y, n) = (read.row, rows.min(h - read.row));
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
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(probe.fbo));
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, Some(pbo));
            gl.pixel_store_i32(glow::PACK_ALIGNMENT, 1);
            // Rows land at the same offset a full readback would put them.
            let offset = (y * w * 4) as u32;
            gl.read_pixels(0, y, w, n, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelPackData::BufferOffset(offset));
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, None);
            if y + n >= h {
                let fence = gl.fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0).map_err(|e| anyhow!(e))?;
                self.pending_probe = Some((fence, w, h));
            } else {
                read.row = y + n;
                self.probe_read = Some(read);
            }
        }
        Ok(true)
    }

    /// Advance the probe without waiting: hand a finished readback to the detection thread,
    /// release the buffer once it's copied, and return a finished detection.
    fn poll_probe(&mut self) -> Option<Finding> {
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
            let t = Instant::now();
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, Some(pbo));
            let ptr = gl.map_buffer_range(glow::PIXEL_PACK_BUFFER, 0, bytes, glow::MAP_READ_BIT);
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
            let ms = t.elapsed().as_secs_f32() * 1000.0;
            self.timing.probe_map_ms_max = self.timing.probe_map_ms_max.max(ms);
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
        if let Some(fence) = self.frame_fence.take() {
            // Non-blocking: only asks whether the last frame's GPU work has finished.
            unsafe {
                if self.gl.client_wait_sync(fence, 0, 0) == glow::TIMEOUT_EXPIRED {
                    self.timing.gpu_behind += 1;
                }
                self.gl.delete_sync(fence);
            }
        }
        let probe_start = Instant::now();
        let (area, native) = self.game_area()?;
        let probe_ms = probe_start.elapsed().as_secs_f32() * 1000.0;
        self.timing.probe_ms_max = self.timing.probe_ms_max.max(probe_ms);
        if self.rotation_mismatch && self.config.area == "auto" {
            // The overlay can't line up with a screen turned the other way: show the game
            // as it is (a clear overlay) and keep probing until the rotation is back in sync.
            unsafe {
                self.gfx
                    .composite(&self.gl, None, (ow, oh), Rect::default(), [0.0; 4], false);
            }
            self.egl.swap(surface)?;
            return Ok(());
        }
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
            self.frame_count += 1;
            let now = Instant::now();
            let delta_ms = now.duration_since(self.last_frame).as_millis().min(1000) as u32;
            self.last_frame = now;
            Self::shade(chain, &self.sensors, src, shaded, self.frame_count, delta_ms, 60.0)?;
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
        let cpu_ms = started.elapsed().as_secs_f32() * 1000.0;
        let swap_start = Instant::now();
        self.egl.swap(surface)?;
        let swap_ms = swap_start.elapsed().as_secs_f32() * 1000.0;
        self.frame_fence = unsafe { self.gl.fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0).ok() };
        // Time from the frame being composed into the capture to our frame being queued.
        let capture_ms = self
            .capture_ts
            .map(|ts| (monotonic_ns() - ts) as f32 / 1e6)
            .unwrap_or(0.0);

        let now = Instant::now();
        let t = &mut self.timing;
        t.drawn += 1;
        t.cpu_ms += cpu_ms;
        t.cpu_ms_max = t.cpu_ms_max.max(cpu_ms);
        t.swap_ms_max = t.swap_ms_max.max(swap_ms);
        t.latency_ms += capture_ms;
        t.latency_ms_max = t.latency_ms_max.max(capture_ms);
        if let Some(prev) = self.last_drawn {
            t.gap_ms_max = t.gap_ms_max.max(now.duration_since(prev).as_secs_f32() * 1000.0);
        }
        self.last_drawn = Some(now);

        let (t0, n, fps) = &mut self.fps_window;
        *n += 1;
        if t0.elapsed() >= Duration::from_secs(1) {
            *fps = *n as f32 / t0.elapsed().as_secs_f32();
            let timing = self.timing.finish(self.captured.swap(0, Ordering::Relaxed));
            self.timing = TimingSums::default();
            self.status.lock().unwrap().timing = timing;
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
            if let Some(fence) = self.frame_fence.take() {
                self.gl.delete_sync(fence);
            }
            if let Some(fence) = self.probe_read.take().and_then(|r| r.drawn) {
                self.gl.delete_sync(fence);
            }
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
