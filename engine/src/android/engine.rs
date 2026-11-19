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
use crate::detect::{self, Detection, Stabilizer};
use crate::layout::{output_rect, OutputMode, Rect};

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
    pub output_rect: Option<Rect>,
    pub preset: Option<String>,
    pub error: Option<String>,
    pub fps: f32,
    pub frame_ms: f32,
    pub paused: bool,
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

pub struct Handle {
    pub tx: Sender<Cmd>,
    pub status: Arc<Mutex<Status>>,
    pub sensors: Arc<Mutex<Sensors>>,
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
            .spawn(move || match Engine::new(loop_tx, st, se) {
                Ok(mut e) => {
                    let _ = ready_tx.send(Ok(()));
                    e.run(rx);
                }
                Err(err) => {
                    let _ = ready_tx.send(Err(err));
                }
            })?;
        ready_rx.recv()??;
        Ok(Self {
            tx,
            status,
            sensors,
            thread: Some(thread),
        })
    }

    pub fn request<T>(&self, make: impl FnOnce(Sender<T>) -> Cmd) -> Result<T> {
        let (tx, rx) = channel();
        self.tx
            .send(make(tx))
            .map_err(|_| anyhow!("engine stopped"))?;
        rx.recv_timeout(Duration::from_secs(30))
            .map_err(|_| anyhow!("engine timed out"))
    }
}

impl Drop for Handle {
    fn drop(&mut self) {
        let _ = self.tx.send(Cmd::Quit);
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
    chain: Option<FilterChain>,
    preset: Option<PathBuf>,
    source: Option<Target>,
    shaded: Option<Target>,
    probe: Option<Target>,
    config: Config,
    stabilizer: Stabilizer,
    frame_count: usize,
    frames_since_probe: u32,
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
            chain: None,
            preset: None,
            source: None,
            shaded: None,
            probe: None,
            config: Config::default(),
            stabilizer: Stabilizer::default(),
            frame_count: 0,
            frames_since_probe: u32::MAX / 2,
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

    fn run(&mut self, rx: Receiver<Cmd>) {
        while let Ok(cmd) = rx.recv() {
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
            }
        }
        self.shutdown();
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
                if c.area != self.config.area || c.threshold != self.config.threshold {
                    self.stabilizer.reset();
                    self.frames_since_probe = u32::MAX / 2;
                }
                self.config = c;
                self.redraw();
            }
            Cmd::ResetDetection => {
                self.stabilizer.reset();
                self.frames_since_probe = u32::MAX / 2;
            }
            Cmd::Paused(p) => {
                // Frames captured while the overlay was visible to capture are stale; drop a few.
                // The system's screenshot preview shows the shaded image for a few seconds;
                // keep the current game area rather than detecting that.
                if self.paused && !p {
                    self.skip_frames = 3;
                    self.detect_holdoff = Some(Instant::now() + Duration::from_secs(4));
                }
                self.paused = p;
                self.status.lock().unwrap().paused = p;
            }
            Cmd::Snapshot(path, reply) => {
                let _ = reply.send(self.snapshot(&path));
            }
            Cmd::FrameAvailable | Cmd::Quit => {}
        }
    }

    fn redraw(&mut self) {
        if self.has_frame && !self.paused {
            if let Err(e) = self.render() {
                log::error!("redraw: {e:#}");
            }
        }
    }

    fn set_capture(&mut self, w: i32, h: i32) -> Result<NativeWindow> {
        self.release_capture();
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
        self.stabilizer.reset();
        self.frames_since_probe = u32::MAX / 2;
        self.status.lock().unwrap().capture_size = (w, h);
        log::info!("capture {w}x{h}");
        Ok(window)
    }

    fn release_capture(&mut self) {
        if let Some(mut c) = self.capture.take() {
            c.held = None;
            unsafe {
                for (_, (img, tex)) in c.imports.drain() {
                    self.gl.delete_texture(tex);
                    self.egl.destroy_image(img);
                }
            }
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
        self.status.lock().unwrap().preset = None;
        let Some(path) = path else {
            return Ok((Vec::new(), false));
        };

        let preset = ShaderPreset::try_parse(&path, features())
            .with_context(|| format!("parse {}", path.display()))?;
        let sensors = uses_sensors(&preset);
        let meta: Vec<_> = librashader::presets::get_parameter_meta(&preset)
            .context("read parameters")?
            .collect();

        let mut last_err = None;
        for glsl_version in [300u16, 310, 320] {
            let options = FilterChainOptions {
                glsl_version,
                use_dsa: false,
                force_no_mipmaps: false,
                disable_cache: true,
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
        self.preset = Some(path.clone());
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
            unsafe { self.gl.bind_texture(GL_TEXTURE_EXTERNAL_OES, Some(tex)) };
            self.egl.bind_image(&img);
            cap.imports.insert(key, (img, tex));
            log::info!("imported capture buffer #{}", cap.imports.len());
        }
        cap.tex = Some(cap.imports[&key].1);
        self.capture_ts = image.timestamp().ok();
        cap.held = Some(image);
        self.has_frame = true;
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
                self.frames_since_probe = self.frames_since_probe.saturating_add(1);
                let held = self.detect_holdoff.is_some_and(|t| Instant::now() < t);
                if self.frames_since_probe >= 30 && !held {
                    self.frames_since_probe = 0;
                    let d = self.probe()?;
                    if self.stabilizer.push(d) {
                        log::info!("game area {:?}", self.stabilizer.current());
                    }
                }
                self.stabilizer.current()
            }
        };
        let rect = detected.map(|d| d.rect).unwrap_or(full);
        Ok(self.with_native(rect, detected))
    }

    fn with_native(&self, rect: Rect, d: Option<Detection>) -> (Rect, (i32, i32)) {
        let native = match (self.config.native_override, self.config.native_detect, d) {
            (Some(n), _, _) => n,
            (None, true, Some(d)) => d.native,
            _ => (rect.w, rect.h),
        };
        (rect, native)
    }

    /// Read the full capture back and look for the game's image.
    fn probe(&mut self) -> Result<Option<Detection>> {
        let cap = self.capture.as_ref().unwrap();
        let (w, h, tex) = (cap.w, cap.h, cap.tex.unwrap());
        if self.probe.as_ref().map(|p| (p.w, p.h)) != Some((w, h)) {
            if let Some(p) = self.probe.take() {
                unsafe { p.delete(&self.gl) };
            }
            self.probe = Some(unsafe { Target::new(&self.gl, w, h)? });
        }
        let probe = self.probe.as_ref().unwrap();
        let t = Instant::now();
        let data = unsafe {
            self.gfx.crop(&self.gl, tex, [0.0, 0.0, 1.0, 1.0], probe);
            probe.read_top_down(&self.gl)
        };
        let frame = detect::Frame {
            data: &data,
            width: w as usize,
            height: h as usize,
            stride: w as usize * 4,
        };
        let d = detect::detect(&frame, self.config.threshold);
        log::debug!("probe {:?} in {:?}", d, t.elapsed());
        Ok(d)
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
        st.content = Some(area);
        st.native = Some((nw, nh));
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
        self.release_capture();
        unsafe {
            for t in [self.source.take(), self.shaded.take(), self.probe.take()]
                .into_iter()
                .flatten()
            {
                t.delete(&self.gl);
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
