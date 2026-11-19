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
    // Emulators center the image; use the screen center when the found area agrees with it.
    let cx = rect.x + rect.w / 2;
    let cy = rect.y + rect.h / 2;
    let centered = (cx - screen.0 / 2).abs() <= w / 4 && (cy - screen.1 / 2).abs() <= h / 4;
    let (x, y) = if centered {
        ((screen.0 - w) / 2, (screen.1 - h) / 2)
    } else {
        (cx - w / 2, cy - h / 2)
    };
    let grown = Rect::new(x, y, w, h);
    grown.contains(&rect).then_some((grown, (kw, kh)))
}

#[inline]
fn differs(a: [u8; 3], b: [u8; 3]) -> bool {
    a.iter().zip(b.iter()).any(|(x, y)| x.abs_diff(*y) > 6)
}

/// Candidate whole-number scale factors (x, y) of the image inside `r`.
fn scale_candidates(f: &Frame, r: Rect) -> (Vec<usize>, Vec<usize>) {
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
    (axis_scales(&xs), axis_scales(&ys))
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
    let found = content_rect(f, threshold)?;
    let (xs, ys) = scale_candidates(f, found);
    if xs.is_empty() || ys.is_empty() {
        return Some(Detection {
            rect: found,
            native: None,
        });
    }
    let pairs = scale_pairs(&xs, &ys);
    let screen = (f.width as i32, f.height as i32);
    // In order of preference: a scale giving a known console resolution; one whose image grows
    // to a known resolution (black edges); the largest factor both axes share; each axis's largest.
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
    let (mut rect, (nw, nh)) = if let Some((_, s)) = exact {
        s
    } else if let Some(g) = grown() {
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
