//! Finds the game's image inside a full-screen capture and its original resolution.
//!
//! Works on a top-down RGBA8 buffer. Emulators that scale with nearest-neighbor at a
//! whole-number factor `k` only change color on pixel columns/rows that are multiples of
//! `k` from the image edge, which is how the original resolution is recovered.

use crate::layout::Rect;

pub struct Frame<'a> {
    pub data: &'a [u8],
    pub width: usize,
    pub height: usize,
    /// Bytes per row.
    pub stride: usize,
}

impl Frame<'_> {
    #[inline]
    fn px(&self, x: usize, y: usize) -> [u8; 3] {
        let i = y * self.stride + x * 4;
        [self.data[i], self.data[i + 1], self.data[i + 2]]
    }

    #[inline]
    fn lit(&self, x: usize, y: usize, threshold: u8) -> bool {
        let [r, g, b] = self.px(x, y);
        r.max(g).max(b) > threshold
    }
}

/// Bounding box of everything brighter than `threshold`. `None` if the frame is all dark.
pub fn content_rect(f: &Frame, threshold: u8) -> Option<Rect> {
    let row_lit = |y: usize| (0..f.width).step_by(2).any(|x| f.lit(x, y, threshold));
    let top = (0..f.height).find(|&y| row_lit(y))?;
    let bottom = (top..f.height).rev().find(|&y| row_lit(y))?;
    let col_lit = |x: usize| (top..=bottom).step_by(2).any(|y| f.lit(x, y, threshold));
    let left = (0..f.width).find(|&x| col_lit(x))?;
    let right = (left..f.width).rev().find(|&x| col_lit(x))?;
    Some(Rect::new(
        left as i32,
        top as i32,
        (right - left + 1) as i32,
        (bottom - top + 1) as i32,
    ))
}

const MAX_SCALE: usize = 16;
const MIN_TRANSITIONS: usize = 64;
const MIN_ALIGNED: f64 = 0.97;

/// Every whole-number scale factor the color changes along one axis agree with, largest first.
///
/// Content made of flat tiles changes color only every few original pixels, so several
/// factors can fit (a 7x image of 8-pixel tiles also fits 14x and 56x); the caller picks.
/// Empty when there's too little detail to tell (a dark or flat scene).
fn axis_scales(transitions: &[usize]) -> Vec<usize> {
    if transitions.len() < MIN_TRANSITIONS {
        return Vec::new();
    }
    let mut ks: Vec<usize> = (2..=MAX_SCALE)
        .rev()
        .filter(|&k| {
            let aligned = transitions.iter().filter(|&&p| p % k == 0).count();
            aligned as f64 / transitions.len() as f64 >= MIN_ALIGNED
        })
        .collect();
    ks.push(1);
    ks
}

/// Original resolutions of common consoles and handhelds.
const KNOWN: &[(i32, i32)] = &[
    (160, 144), // Game Boy, Game Boy Color
    (160, 152), // Neo Geo Pocket
    (160, 102), // Lynx
    (224, 144), // WonderSwan
    (240, 160), // Game Boy Advance
    (256, 192), // DS (one screen)
    (256, 384), // DS (both screens)
    (256, 224), // SNES, NES (cropped)
    (256, 240), // NES
    (256, 239), // SNES (overscan)
    (288, 224),
    (304, 224), // Neo Geo (cropped)
    (320, 224), // Genesis, Neo Geo
    (320, 240), // PlayStation, Saturn
    (336, 240),
    (384, 224), // CPS arcade
    (400, 240), // 3DS top screen
    (480, 272), // PSP
    (512, 448), // SNES hi-res
    (640, 480),
];

fn is_known(w: i32, h: i32) -> bool {
    KNOWN
        .iter()
        .any(|&(kw, kh)| (kw - w).abs() <= 1 && (kh - h).abs() <= 1)
}

/// Candidate scale pairs: square pixels first, then the rest, each largest first.
fn scale_pairs(xs: &[usize], ys: &[usize]) -> Vec<(usize, usize)> {
    let mut pairs: Vec<(usize, usize)> = xs
        .iter()
        .filter(|k| ys.contains(k))
        .map(|&k| (k, k))
        .collect();
    for &kx in xs {
        for &ky in ys {
            if kx != ky {
                pairs.push((kx, ky));
            }
        }
    }
    pairs
}

/// The image's area snapped to whole original pixels at scale `k`, and its original size.
fn snap(rect: Rect, k: (usize, usize)) -> (Rect, (i32, i32)) {
    let nw = ((rect.w as f64) / k.0 as f64).round().max(1.0) as i32;
    let nh = ((rect.h as f64) / k.1 as f64).round().max(1.0) as i32;
    let (sw, sh) = (nw * k.0 as i32, nh * k.1 as i32);
    (
        Rect::new(
            rect.x - (sw - rect.w) / 2,
            rect.y - (sh - rect.h) / 2,
            sw,
            sh,
        ),
        (nw, nh),
    )
}

/// Scenes with black edges hide part of the image. If the found image fits inside a known
/// resolution at the same scale, use that whole resolution, centered where the emulator draws it.
fn grow_to_known(
    rect: Rect,
    k: (usize, usize),
    native: (i32, i32),
    screen: (i32, i32),
) -> Option<(Rect, (i32, i32))> {
    if is_known(native.0, native.1) || k.0 < 2 || k.1 < 2 {
        return None;
    }
    let (kx, ky) = (k.0 as i32, k.1 as i32);
    let &(kw, kh) = KNOWN
        .iter()
        .filter(|&&(kw, kh)| kw >= native.0 && kh >= native.1)
        .filter(|&&(kw, kh)| kw - native.0 <= native.0 / 2 && kh - native.1 <= native.1 / 2)
        .filter(|&&(kw, kh)| kw * kx <= screen.0 && kh * ky <= screen.1)
        .min_by_key(|&&(kw, kh)| kw * kh)?;
    let (w, h) = (kw * kx, kh * ky);
    placements(rect, w, h, screen)
        .find(|grown| grown.contains(&rect))
        .map(|grown| (grown, (kw, kh)))
}

/// Where a `w` x `h` game image holding the found `rect` may sit, most likely first: centered
/// on the screen (most emulators), then around what was found (RetroArch on a portrait screen
/// draws the image at the top).
fn placements(rect: Rect, w: i32, h: i32, screen: (i32, i32)) -> impl Iterator<Item = Rect> {
    let cx = rect.x + rect.w / 2;
    let cy = rect.y + rect.h / 2;
    let centered = (cx - screen.0 / 2).abs() <= w / 4 && (cy - screen.1 / 2).abs() <= h / 4;
    let on_screen = Rect::new((screen.0 - w) / 2, (screen.1 - h) / 2, w, h);
    let around = Rect::new(cx - w / 2, cy - h / 2, w, h);
    centered.then_some(on_screen).into_iter().chain(std::iter::once(around))
}

/// A fractional scale along one axis (7.5x when an emulator fits 144 lines to a 1080-line
/// screen with nearest-neighbor). Original pixels then alternate between two widths (7 and 8),
/// so no whole number fits the color changes; find the factor and phase whose rounded pixel
/// edges land exactly on them. `None` when nothing fits well enough.
fn fractional_scale(transitions: &[usize]) -> Option<f64> {
    if transitions.len() < MIN_TRANSITIONS {
        return None;
    }
    let mut edges = transitions.to_vec();
    edges.sort_unstable();
    edges.dedup();
    // The narrowest common gap between neighboring edges is one original pixel, rounded down.
    // One-pixel gaps are rounding doubles (an edge drawn a row early in some columns), not
    // original pixels; a rare narrower gap is a stray edge.
    let mut counts = [0usize; MAX_SCALE + 1];
    for w in edges.windows(2) {
        counts[(w[1] - w[0]).min(MAX_SCALE)] += 1;
    }
    let common = (edges.len() / 20).max(3);
    let narrowest = (2..MAX_SCALE).find(|&g| counts[g] >= common)?;
    const PHASES: usize = 16;
    let mut best: Option<(usize, f64)> = None;
    let mut tied_to = 0.0;
    let steps = 1000;
    for i in 1..steps {
        let s = narrowest as f64 + i as f64 / steps as f64;
        let hits = (0..PHASES)
            .map(|ph| {
                let phase = ph as f64 / PHASES as f64;
                // Screen x shows original pixel floor((x + 0.5) / s - phase); edge j sits at
                // ceil(t) for t = (j + phase) * s - 0.5. Where t is a whole number the GPU's
                // rounding can put the edge one pixel later, and it varies across the image,
                // so accept t..=t+1. Positions are relative to the first edge.
                let origin = (phase * s - 0.5).ceil();
                edges
                    .iter()
                    .filter(|&&p| {
                        let j = ((p as f64 + origin + 0.5) / s - phase).round();
                        let d = p as f64 + origin - ((j + phase) * s - 0.5);
                        (-1e-6..=1.0 + 1e-6).contains(&d)
                    })
                    .count()
            })
            .max()
            .unwrap_or(0);
        match best {
            Some((h, _)) if hits < h => {}
            Some((h, _)) if hits == h => tied_to = s,
            _ => {
                best = Some((hits, s));
                tied_to = s;
            }
        }
    }
    let (hits, from) = best?;
    (hits as f64 / edges.len() as f64 >= MIN_ALIGNED).then_some((from + tied_to) / 2.0)
}

/// With a fractional scale the emulator fits the image to the screen on one axis. If a known
/// resolution at this scale fills the screen's width or height and holds what was found, use it.
fn fit_to_known(rect: Rect, s: (f64, f64), native: (i32, i32), screen: (i32, i32)) -> Option<(Rect, (i32, i32))> {
    let fills = |n: i32, k: f64, len: i32| ((n as f64 * k).round() as i32 - len).abs() <= 2;
    let &(kw, kh) = KNOWN
        .iter()
        .filter(|&&(kw, kh)| kw + 1 >= native.0 && kh + 1 >= native.1)
        .filter(|&&(kw, kh)| fills(kw, s.0, screen.0) || fills(kh, s.1, screen.1))
        .filter(|&&(kw, kh)| (kw as f64 * s.0).round() as i32 <= screen.0 + 2 && (kh as f64 * s.1).round() as i32 <= screen.1 + 2)
        .min_by_key(|&&(kw, kh)| kw * kh)?;
    let w = ((kw as f64 * s.0).round() as i32).min(screen.0);
    let h = ((kh as f64 * s.1).round() as i32).min(screen.1);
    placements(rect, w, h, screen)
        .find(|f| Rect::new(f.x - 2, f.y - 2, f.w + 4, f.h + 4).contains(&rect))
        .map(|fitted| (fitted, (kw, kh)))
}

#[inline]
fn differs(a: [u8; 3], b: [u8; 3]) -> bool {
    a.iter().zip(b.iter()).any(|(x, y)| x.abs_diff(*y) > 6)
}

/// Positions (relative to `r`) where the color changes, along x and along y.
fn transitions(f: &Frame, r: Rect) -> (Vec<usize>, Vec<usize>) {
    let (rx, ry, rw, rh) = (r.x as usize, r.y as usize, r.w as usize, r.h as usize);
    let mut xs = Vec::new();
    let row_step = (rh / 48).max(1);
    for y in (ry..ry + rh).step_by(row_step) {
        let mut prev = f.px(rx, y);
        for x in rx + 1..rx + rw {
            let cur = f.px(x, y);
            if differs(prev, cur) {
                xs.push(x - rx);
            }
            prev = cur;
        }
    }
    let mut ys = Vec::new();
    let col_step = (rw / 48).max(1);
    for x in (rx..rx + rw).step_by(col_step) {
        let mut prev = f.px(x, ry);
        for y in ry + 1..ry + rh {
            let cur = f.px(x, y);
            if differs(prev, cur) {
                ys.push(y - ry);
            }
            prev = cur;
        }
    }
    (xs, ys)
}

/// Detected game image: where it is on screen and its original resolution.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Detection {
    pub rect: Rect,
    /// `None` when the scene has too little detail to measure the scale.
    pub native: Option<(i32, i32)>,
}

impl Detection {
    /// Whether the original size is a known console resolution.
    pub fn is_known(&self) -> bool {
        self.native.is_some_and(|(w, h)| is_known(w, h))
    }
}

pub fn detect(f: &Frame, threshold: u8) -> Option<Detection> {
    detect_in(f, content_rect(f, threshold)?)
}

/// [detect] for a content rect already found, so a caller that also needs the rect scans once.
pub fn detect_in(f: &Frame, found: Rect) -> Option<Detection> {
    let (tx, ty) = transitions(f, found);
    let (xs, ys) = (axis_scales(&tx), axis_scales(&ty));
    if xs.is_empty() || ys.is_empty() {
        return Some(Detection {
            rect: found,
            native: None,
        });
    }
    let pairs = scale_pairs(&xs, &ys);
    let screen = (f.width as i32, f.height as i32);
    // In order of preference: a scale giving a known console resolution; one whose image grows
    // to a known resolution (black edges); a fractional scale that fits a known resolution to
    // the screen; the largest factor both axes share; each axis's largest.
    let exact = pairs
        .iter()
        .map(|&k| (k, snap(found, k)))
        .find(|(_, (_, n))| is_known(n.0, n.1));
    let grown = || {
        pairs.iter().find_map(|&k| {
            let (r, n) = snap(found, k);
            grow_to_known(r, k, n, screen)
        })
    };
    let fractional = || {
        let s = (fractional_scale(&tx)?, fractional_scale(&ty)?);
        let native = (
            (found.w as f64 / s.0).round().max(1.0) as i32,
            (found.h as f64 / s.1).round().max(1.0) as i32,
        );
        fit_to_known(found, s, native, screen)
    };
    let (mut rect, (nw, nh)) = if let Some((_, s)) = exact {
        s
    } else if let Some(g) = grown() {
        g
    } else if let Some(g) = fractional() {
        g
    } else if let Some(&k) = xs.iter().find(|k| **k > 1 && ys.contains(k)) {
        snap(found, (k, k))
    } else {
        snap(found, (xs[0], ys[0]))
    };
    rect = rect.clamp_to(screen.0, screen.1);
    Some(Detection {
        rect: rect.clamp_to(f.width as i32, f.height as i32),
        native: Some((nw, nh)),
    })
}

/// Whether the capture holds the screen turned the other way: Android reports one rotation
/// while the screen shows the other (seen on the Retroid Pocket Classic), so the recording
/// shrinks the real screen into the wrong shape with black bars on two sides. `found` is the
/// lit area. A portrait app boxed on a landscape screen looks the same, so the caller also
/// checks that no game was measured.
pub fn rotated_screen(f: &Frame, found: Rect) -> bool {
    let (w, h) = (f.width as i32, f.height as i32);
    if w == h {
        return false;
    }
    // The turned screen fills the short side; its long side shrinks to short * short / long.
    let (short, long) = (w.min(h), w.max(h));
    let inner = ((short as f64) * (short as f64) / (long as f64)).round() as i32;
    let bar = (long - inner) / 2;
    if bar < 8 {
        return false;
    }
    // The image reaches both bars (within rounding) and the bars are pure black.
    let (start, end) = if w > h { (found.x, found.x + found.w) } else { (found.y, found.y + found.h) };
    if (start - bar).abs() > 2 || (end - (bar + inner)).abs() > 2 {
        return false;
    }
    let black = |x: usize, y: usize| f.px(x, y).iter().all(|&c| c <= 2);
    let bar = bar as usize - 2;
    if w > h {
        (0..f.height).step_by(4).all(|y| (0..bar).all(|x| black(x, y) && black(f.width - 1 - x, y)))
    } else {
        (0..bar).all(|y| (0..f.width).step_by(4).all(|x| black(x, y) && black(x, f.height - 1 - y)))
    }
}

/// Smooths detections over time so a dark scene doesn't shrink the game area.
#[derive(Default)]
pub struct Stabilizer {
    current: Option<Detection>,
    candidate: Option<Detection>,
    seen: u32,
}

impl Stabilizer {
    pub fn current(&self) -> Option<Detection> {
        self.current
    }

    pub fn reset(&mut self) {
        *self = Self::default();
    }

    /// Feed one detection; returns true when the accepted result changed.
    pub fn push(&mut self, d: Option<Detection>) -> bool {
        let Some(d) = d else { return false };
        // A dark or plain scene inside a game we've already measured says nothing new.
        if let Some(c) = self.current {
            if c.is_known() && !d.is_known() && c.rect.contains(&d.rect) {
                self.candidate = None;
                self.seen = 0;
                return false;
            }
        }
        if self.current == Some(d) {
            self.candidate = None;
            self.seen = 0;
            return false;
        }
        if self.candidate == Some(d) {
            self.seen += 1;
        } else {
            self.candidate = Some(d);
            self.seen = 1;
        }
        // A smaller area inside the current one is usually a dark scene; wait longer.
        let needed = match self.current {
            // Two matching looks, so a frame caught mid-transition isn't taken as the game.
            None => 2,
            Some(c) if c.rect.contains(&d.rect) => 6,
            // Leaving a measured game for something unmeasured is usually an overlay (a
            // screenshot preview, a menu popup); be sure before giving up the game.
            Some(c) if c.is_known() && !d.is_known() => 10,
            // Toasts and volume popups over the game last a second or two; outlast them.
            Some(_) => 3,
        };
        if self.seen >= needed {
            self.current = Some(d);
            self.candidate = None;
            self.seen = 0;
            return true;
        }
        false
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Draws a pseudo-random `nw` x `nh` image scaled by `k`, centered on a black screen.
    fn synth(sw: usize, sh: usize, nw: usize, nh: usize, kx: usize, ky: usize) -> (Vec<u8>, Rect) {
        let mut buf = vec![0u8; sw * sh * 4];
        let (w, h) = (nw * kx, nh * ky);
        let (ox, oy) = ((sw - w) / 2, (sh - h) / 2);
        for y in 0..h {
            for x in 0..w {
                let (sx, sy) = (x / kx, y / ky);
                let v = ((sx * 7 + sy * 13 + (sx * sy) % 5) % 200 + 40) as u8;
                let i = ((oy + y) * sw + ox + x) * 4;
                buf[i] = v;
                buf[i + 1] = v.wrapping_mul(3);
                buf[i + 2] = 255 - v;
                buf[i + 3] = 255;
            }
        }
        (buf, Rect::new(ox as i32, oy as i32, w as i32, h as i32))
    }

    #[test]
    fn gbc_integer_scaled() {
        let (buf, rect) = synth(1920, 1080, 160, 144, 7, 7);
        let f = Frame {
            data: &buf,
            width: 1920,
            height: 1080,
            stride: 1920 * 4,
        };
        let d = detect(&f, 16).unwrap();
        assert_eq!(d.rect, rect);
        assert_eq!(d.native, Some((160, 144)));
    }

    #[test]
    fn non_square_pixels() {
        let (buf, rect) = synth(1920, 1080, 256, 224, 5, 4);
        let f = Frame {
            data: &buf,
            width: 1920,
            height: 1080,
            stride: 1920 * 4,
        };
        let d = detect(&f, 16).unwrap();
        assert_eq!(d.rect, rect);
        assert_eq!(d.native, Some((256, 224)));
    }

    /// 8x8 flat tiles scaled by `k`, with `edge` original pixels of black inside the image.
    fn tiles(sw: usize, sh: usize, nw: usize, nh: usize, k: usize, edge: usize) -> Vec<u8> {
        let mut buf = vec![0u8; sw * sh * 4];
        let (ox, oy) = ((sw - nw * k) / 2, (sh - nh * k) / 2);
        for y in 0..nh * k {
            for x in 0..nw * k {
                let (sx, sy) = (x / k, y / k);
                if sx < edge || sy < edge || sx >= nw - edge || sy >= nh - edge {
                    continue;
                }
                let t = (sx / 8 * 37 + sy / 8 * 91) % 180 + 50;
                let i = ((oy + y) * sw + ox + x) * 4;
                buf[i] = t as u8;
                buf[i + 1] = (t * 3 % 200 + 40) as u8;
                buf[i + 2] = (255 - t) as u8;
            }
        }
        buf
    }

    #[test]
    fn coarse_tiles_pick_known_resolution() {
        let buf = tiles(1920, 1080, 160, 144, 7, 0);
        let f = Frame {
            data: &buf,
            width: 1920,
            height: 1080,
            stride: 1920 * 4,
        };
        let d = detect(&f, 16).unwrap();
        assert_eq!(d.native, Some((160, 144)));
        assert_eq!(d.rect, Rect::new(400, 36, 1120, 1008));
    }

    #[test]
    fn black_edges_grow_to_full_image() {
        let buf = tiles(1920, 1080, 160, 144, 7, 8);
        let f = Frame {
            data: &buf,
            width: 1920,
            height: 1080,
            stride: 1920 * 4,
        };
        let d = detect(&f, 16).unwrap();
        assert_eq!(d.native, Some((160, 144)));
        assert_eq!(d.rect, Rect::new(400, 36, 1120, 1008));
    }

    /// A `nw` x `nh` image scaled by a fractional `s` with nearest-neighbor, centered. Only the
    /// original pixels inside `lit` (x0, y0, x1, y1) are drawn; the rest stay black.
    fn fractional(sw: usize, sh: usize, nw: usize, nh: usize, s: f64, lit: (usize, usize, usize, usize)) -> (Vec<u8>, Rect) {
        let mut buf = vec![0u8; sw * sh * 4];
        let (w, h) = ((nw as f64 * s).round() as usize, (nh as f64 * s).round() as usize);
        let (ox, oy) = ((sw - w) / 2, (sh - h) / 2);
        for y in 0..h {
            for x in 0..w {
                let (sx, sy) = (((x as f64 + 0.5) / s) as usize, ((y as f64 + 0.5) / s) as usize);
                if sx < lit.0 || sy < lit.1 || sx >= lit.2 || sy >= lit.3 {
                    continue;
                }
                let v = ((sx * 7 + sy * 13 + (sx * sy) % 5) % 200 + 40) as u8;
                let i = ((oy + y) * sw + ox + x) * 4;
                buf[i] = v;
                buf[i + 1] = v.wrapping_mul(3);
                buf[i + 2] = 255 - v;
            }
        }
        (buf, Rect::new(ox as i32, oy as i32, w as i32, h as i32))
    }

    #[test]
    fn gbc_fitted_to_screen_height() {
        let (buf, rect) = fractional(1920, 1080, 160, 144, 7.5, (0, 0, 160, 144));
        let f = Frame {
            data: &buf,
            width: 1920,
            height: 1080,
            stride: 1920 * 4,
        };
        let d = detect(&f, 16).unwrap();
        assert_eq!(d.native, Some((160, 144)));
        assert_eq!(d.rect, rect);
    }

    #[test]
    fn gbc_at_top_of_portrait_screen() {
        // RetroArch on a 1080x1240 portrait screen: 160x144 at 6.75x, drawn at the top.
        let (w, h, sh) = (1080, 972, 1240);
        let (game, rect) = fractional(w, h, 160, 144, 6.75, (0, 0, 160, 144));
        assert_eq!(rect, Rect::new(0, 0, w as i32, h as i32));
        let mut buf = game;
        buf.resize(w * sh * 4, 0);
        let f = Frame {
            data: &buf,
            width: w,
            height: sh,
            stride: w * 4,
        };
        let d = detect(&f, 16).unwrap();
        assert_eq!(d.native, Some((160, 144)));
        assert_eq!(d.rect, rect);
    }

    /// A 1080x1240 portrait screen with a GBC game along the top at 6.75x.
    fn portrait_gbc() -> Vec<u8> {
        let (mut buf, _) = fractional(1080, 972, 160, 144, 6.75, (0, 0, 160, 144));
        buf.resize(1080 * 1240 * 4, 0);
        buf
    }

    #[test]
    fn screen_turned_into_landscape_capture() {
        // The real screen is portrait but the capture is landscape: Android shrinks the
        // screen to 941x1080 and puts black bars either side, smoothing as it scales.
        let src = portrait_gbc();
        let (sw, sh, cw, ch) = (1080usize, 1240usize, 1240usize, 1080usize);
        let inner = 941;
        let x0 = (cw - inner) / 2;
        let mut buf = vec![0u8; cw * ch * 4];
        for y in 0..ch {
            for x in 0..inner {
                // Average a 2x2 neighborhood of the source, like a filtered scale.
                let fx = (x as f64 + 0.5) * sw as f64 / inner as f64 - 0.5;
                let fy = (y as f64 + 0.5) * sh as f64 / ch as f64 - 0.5;
                let (x1, y1) = (fx.max(0.0) as usize, fy.max(0.0) as usize);
                let (x2, y2) = ((x1 + 1).min(sw - 1), (y1 + 1).min(sh - 1));
                for c in 0..4 {
                    let p = |x: usize, y: usize| src[(y * sw + x) * 4 + c] as u32;
                    let v = (p(x1, y1) + p(x2, y1) + p(x1, y2) + p(x2, y2)) / 4;
                    buf[(y * cw + x0 + x) * 4 + c] = v as u8;
                }
            }
        }
        let f = Frame {
            data: &buf,
            width: cw,
            height: ch,
            stride: cw * 4,
        };
        let found = content_rect(&f, 16).unwrap();
        assert!(rotated_screen(&f, found));
        assert!(!detect(&f, 16).unwrap().is_known());
    }

    #[test]
    fn normal_screens_are_not_turned() {
        let buf = portrait_gbc();
        let f = Frame {
            data: &buf,
            width: 1080,
            height: 1240,
            stride: 1080 * 4,
        };
        assert!(!rotated_screen(&f, content_rect(&f, 16).unwrap()));
        // A GBC game at 7.5x on a landscape screen has narrow bars, not turned-screen ones.
        let (buf, _) = fractional(1240, 1080, 160, 144, 7.5, (0, 0, 160, 144));
        let f = Frame {
            data: &buf,
            width: 1240,
            height: 1080,
            stride: 1240 * 4,
        };
        assert!(!rotated_screen(&f, content_rect(&f, 16).unwrap()));
    }

    #[test]
    fn dark_scene_at_fractional_scale_finds_whole_screen() {
        // Only a band of text in the middle is lit, like a title card on black.
        let (buf, rect) = fractional(1920, 1080, 160, 144, 7.5, (24, 48, 136, 96));
        let f = Frame {
            data: &buf,
            width: 1920,
            height: 1080,
            stride: 1920 * 4,
        };
        let d = detect(&f, 16).unwrap();
        assert_eq!(d.native, Some((160, 144)));
        assert_eq!(d.rect, rect);
    }

    /// `DETECT_RGBA=frame.rgba DETECT_SIZE=1080x1240 cargo test --lib detect_file -- --ignored
    /// --nocapture` runs detection on a raw RGBA capture (1920x1080 unless DETECT_SIZE says
    /// otherwise) and prints what each step found.
    #[test]
    #[ignore]
    fn detect_file() {
        let Ok(path) = std::env::var("DETECT_RGBA") else { return };
        let (width, height) = std::env::var("DETECT_SIZE")
            .ok()
            .and_then(|s| {
                let (w, h) = s.split_once('x')?;
                Some((w.parse().ok()?, h.parse().ok()?))
            })
            .unwrap_or((1920, 1080));
        let buf = std::fs::read(path).unwrap();
        let f = Frame {
            data: &buf,
            width,
            height,
            stride: width * 4,
        };
        let found = content_rect(&f, 16).unwrap();
        let (tx, ty) = transitions(&f, found);
        eprintln!("found {found:?}, {} x / {} y edges", tx.len(), ty.len());
        eprintln!("integer x {:?} y {:?}", axis_scales(&tx), axis_scales(&ty));
        eprintln!("fractional x {:?} y {:?}", fractional_scale(&tx), fractional_scale(&ty));
        for (axis, t) in [("x", &tx), ("y", &ty)] {
            let mut e = t.clone();
            e.sort_unstable();
            e.dedup();
            let mut gaps = std::collections::BTreeMap::new();
            for w in e.windows(2) {
                *gaps.entry(w[1] - w[0]).or_insert(0) += 1;
            }
            eprintln!("{axis} edges {} first {:?} gaps {:?}", e.len(), &e[..20.min(e.len())], gaps);
        }
        eprintln!("detect {:?}", detect(&f, 16));
    }

    #[test]
    fn all_black_is_none() {
        let buf = vec![0u8; 64 * 64 * 4];
        let f = Frame {
            data: &buf,
            width: 64,
            height: 64,
            stride: 256,
        };
        assert!(detect(&f, 16).is_none());
    }

    #[test]
    fn stabilizer_resists_dark_scene() {
        let big = Detection {
            rect: Rect::new(0, 0, 100, 100),
            native: Some((10, 10)),
        };
        let small = Detection {
            rect: Rect::new(10, 10, 50, 50),
            native: Some((5, 5)),
        };
        let mut s = Stabilizer::default();
        assert!(!s.push(Some(big)));
        assert!(s.push(Some(big)));
        for _ in 0..5 {
            assert!(!s.push(Some(small)));
        }
        assert!(s.push(Some(small)));
        assert_eq!(s.current(), Some(small));
    }

    #[test]
    fn plain_scene_keeps_known_game() {
        let game = Detection {
            rect: Rect::new(400, 36, 1120, 1008),
            native: Some((160, 144)),
        };
        let dialog = Detection {
            rect: Rect::new(600, 400, 300, 100),
            native: None,
        };
        let mut s = Stabilizer::default();
        s.push(Some(game));
        s.push(Some(game));
        for _ in 0..20 {
            assert!(!s.push(Some(dialog)));
        }
        assert_eq!(s.current(), Some(game));
    }

    #[test]
    fn flat_frame_has_unknown_scale() {
        let mut buf = vec![0u8; 400 * 300 * 4];
        for px in buf.chunks_exact_mut(4).skip(400 * 100).take(400 * 100) {
            px[0] = 200;
        }
        let f = Frame {
            data: &buf,
            width: 400,
            height: 300,
            stride: 1600,
        };
        assert_eq!(detect(&f, 16).unwrap().native, None);
    }
}
