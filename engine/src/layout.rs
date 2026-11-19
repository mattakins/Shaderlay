//! Pure geometry: where the game sits on screen and where the shaded image goes.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct Rect {
    pub x: i32,
    pub y: i32,
    pub w: i32,
    pub h: i32,
}

impl Rect {
    pub fn new(x: i32, y: i32, w: i32, h: i32) -> Self {
        Self { x, y, w, h }
    }

    pub fn is_empty(&self) -> bool {
        self.w <= 0 || self.h <= 0
    }

    pub fn contains(&self, other: &Rect) -> bool {
        other.x >= self.x
            && other.y >= self.y
            && other.x + other.w <= self.x + self.w
            && other.y + other.h <= self.y + self.h
    }

    /// Clamp to a `w` x `h` surface.
    pub fn clamp_to(&self, w: i32, h: i32) -> Rect {
        let x0 = self.x.clamp(0, w);
        let y0 = self.y.clamp(0, h);
        let x1 = (self.x + self.w).clamp(0, w);
        let y1 = (self.y + self.h).clamp(0, h);
        Rect::new(x0, y0, x1 - x0, y1 - y0)
    }
}

/// How the shaded image is placed on screen.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum OutputMode {
    /// Exactly over the game's own image.
    #[default]
    Match,
    /// Largest whole-number multiple of the native resolution, centered.
    Integer,
    /// Largest size that keeps the game's aspect ratio, centered.
    Fit,
    /// Whole screen.
    Stretch,
}

/// Place the shaded image on a `screen_w` x `screen_h` surface.
///
/// `content` is the game's image on screen; `native` is its original resolution.
pub fn output_rect(
    mode: OutputMode,
    screen_w: i32,
    screen_h: i32,
    content: Rect,
    native: (i32, i32),
) -> Rect {
    let (nw, nh) = (native.0.max(1), native.1.max(1));
    match mode {
        OutputMode::Match => content,
        OutputMode::Stretch => Rect::new(0, 0, screen_w, screen_h),
        OutputMode::Integer => {
            let k = (screen_w / nw).min(screen_h / nh).max(1);
            centered(screen_w, screen_h, nw * k, nh * k)
        }
        OutputMode::Fit => {
            // Keep the on-screen aspect ratio, which already includes any pixel aspect
            // correction the emulator applied.
            let (aw, ah) = if content.is_empty() {
                (nw as f64, nh as f64)
            } else {
                (content.w as f64, content.h as f64)
            };
            let s = (screen_w as f64 / aw).min(screen_h as f64 / ah);
            centered(
                screen_w,
                screen_h,
                (aw * s).round() as i32,
                (ah * s).round() as i32,
            )
        }
    }
}

fn centered(screen_w: i32, screen_h: i32, w: i32, h: i32) -> Rect {
    Rect::new((screen_w - w) / 2, (screen_h - h) / 2, w, h)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn integer_gbc_on_1080p() {
        // 160x144 at 7x = 1120x1008, bars on all four sides.
        let r = output_rect(OutputMode::Integer, 1920, 1080, Rect::default(), (160, 144));
        assert_eq!(r, Rect::new(400, 36, 1120, 1008));
    }

    #[test]
    fn integer_never_below_one() {
        let r = output_rect(OutputMode::Integer, 100, 100, Rect::default(), (320, 240));
        assert_eq!(r, Rect::new(-110, -70, 320, 240));
    }

    #[test]
    fn fit_keeps_aspect() {
        let content = Rect::new(400, 36, 1120, 1008);
        let r = output_rect(OutputMode::Fit, 1920, 1080, content, (160, 144));
        assert_eq!(r, Rect::new(360, 0, 1200, 1080));
    }

    #[test]
    fn match_is_content() {
        let content = Rect::new(10, 20, 30, 40);
        assert_eq!(
            output_rect(OutputMode::Match, 1920, 1080, content, (1, 1)),
            content
        );
    }
}
