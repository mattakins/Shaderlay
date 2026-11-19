//! A small animated pixel-art scene for previewing shaders inside the app.
//!
//! Drawn at a handheld-style 160x144 so CRT and LCD shaders show their scanlines and grids
//! clearly. Flat colors, hard edges, a gradient and a color strip give every kind of shader
//! something to work on.

pub const W: usize = 160;
pub const H: usize = 144;

type Rgb = [u8; 3];

const SKY: [Rgb; 4] = [[42, 34, 96], [72, 64, 160], [118, 120, 214], [178, 196, 240]];
const SUN: Rgb = [255, 206, 84];
const SUN_EDGE: Rgb = [244, 138, 52];
const CLOUD: Rgb = [246, 248, 255];
const CLOUD_SHADE: Rgb = [196, 206, 236];
const HILL_FAR: Rgb = [58, 120, 112];
const HILL_NEAR: Rgb = [70, 168, 92];
const GRASS: Rgb = [120, 208, 84];
const DIRT: [Rgb; 2] = [[150, 92, 52], [126, 74, 42]];
const OUTLINE: Rgb = [28, 22, 40];

/// The hero: a cheerful round blob with feet, 12x12. '#' outline, 'o' body, 'w' eye white,
/// 'p' pupil, 'c' cheek.
const HERO: [&str; 12] = [
    "....####....",
    "..##oooo##..",
    ".#oooooooo#.",
    "#oowpooowpo#",
    "#oowpooowpo#",
    "#oooooooooo#",
    "#ocooooooco#",
    "#oooo##oooo#",
    ".#oooooooo#.",
    "..##oooo##..",
    "..#o#..#o#..",
    "..##....##..",
];
const HERO_BODY: Rgb = [236, 92, 128];
const HERO_CHEEK: Rgb = [255, 160, 176];

/// A test strip of saturated and neutral colors along the bottom.
const STRIP: [Rgb; 8] = [
    [128, 128, 128],
    [255, 255, 255],
    [228, 48, 48],
    [52, 200, 72],
    [48, 96, 232],
    [248, 224, 48],
    [48, 216, 224],
    [208, 64, 208],
];

fn put(buf: &mut [u8], x: i32, y: i32, c: Rgb) {
    if x < 0 || y < 0 || x >= W as i32 || y >= H as i32 {
        return;
    }
    let i = (y as usize * W + x as usize) * 4;
    buf[i..i + 3].copy_from_slice(&c);
    buf[i + 3] = 255;
}

fn cloud(buf: &mut [u8], cx: i32, cy: i32) {
    for (dx, dy, r) in [(0, 0, 7), (8, -3, 6), (15, 1, 5), (-8, 2, 5)] {
        for y in -r..=r {
            for x in -r..=r {
                if x * x + y * y <= r * r {
                    let shade = y > r / 2;
                    put(buf, cx + dx + x, cy + dy + y, if shade { CLOUD_SHADE } else { CLOUD });
                }
            }
        }
    }
}

/// Draw frame `t` (in frames at 30 per second) into a top-down 160x144 RGBA buffer.
pub fn draw(t: u32, buf: &mut [u8]) {
    assert_eq!(buf.len(), W * H * 4);
    let horizon = 92;

    // Sky in four bands, dithered where they meet.
    for y in 0..horizon {
        let f = y as f32 / horizon as f32 * (SKY.len() - 1) as f32;
        let band = f as usize;
        let frac = f - band as f32;
        for x in 0..W as i32 {
            let dither = ((x + y as i32) % 2 == 0) && frac > 0.5;
            let c = SKY[(band + dither as usize).min(SKY.len() - 1)];
            put(buf, x, y as i32, c);
        }
    }

    // Sun with a darker rim.
    let (sx, sy, sr) = (124, 26, 12);
    for y in -sr..=sr {
        for x in -sr..=sr {
            let d = x * x + y * y;
            if d <= sr * sr {
                put(buf, sx + x, sy + y, if d > (sr - 2) * (sr - 2) { SUN_EDGE } else { SUN });
            }
        }
    }

    // Clouds drifting left and wrapping.
    let drift = (t / 3) as i32;
    cloud(buf, 40 - drift % 200 + 20, 22);
    cloud(buf, 150 - (drift / 2) % 220 + 30, 44);

    // Two layers of rolling hills.
    for x in 0..W as i32 {
        let far = 70.0 + 8.0 * ((x as f32) * 0.045).sin() + 4.0 * ((x as f32) * 0.11 + 1.0).sin();
        let near = 82.0 + 6.0 * ((x as f32) * 0.07 + 2.0).sin();
        for y in far as i32..horizon as i32 {
            put(buf, x, y, if y < near as i32 { HILL_FAR } else { HILL_NEAR });
        }
    }

    // Grass edge and a checkered dirt floor.
    for x in 0..W as i32 {
        let tuft = if (x * 7 + 3) % 11 == 0 { 2 } else { 1 };
        for y in horizon as i32 - tuft..horizon as i32 + 3 {
            put(buf, x, y, GRASS);
        }
        for y in horizon as i32 + 3..H as i32 - 10 {
            put(buf, x, y, DIRT[((x / 8 + y / 8) % 2) as usize]);
        }
    }

    // The hero hops along the grass.
    let hop = [0, 1, 3, 4, 4, 3, 1, 0][((t / 3) % 8) as usize];
    let hx = 30 + ((t / 2) % 100) as i32;
    let hy = horizon as i32 - 12 - hop;
    for (row, line) in HERO.iter().enumerate() {
        for (col, ch) in line.chars().enumerate() {
            let c = match ch {
                '#' => OUTLINE,
                'o' => HERO_BODY,
                'c' => HERO_CHEEK,
                'w' => [255, 255, 255],
                'p' => OUTLINE,
                _ => continue,
            };
            put(buf, hx + col as i32, hy + row as i32, c);
        }
    }

    // Color test strip.
    let sw = W as i32 / STRIP.len() as i32;
    for (i, c) in STRIP.iter().enumerate() {
        for y in H as i32 - 10..H as i32 {
            for x in 0..sw {
                put(buf, i as i32 * sw + x, y, *c);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fills_every_pixel() {
        let mut buf = vec![0u8; W * H * 4];
        for t in [0, 17, 500] {
            draw(t, &mut buf);
            assert!(buf.chunks_exact(4).all(|p| p[3] == 255));
        }
    }

    /// `PREVIEW_PPM=out.ppm cargo test --lib dump_preview -- --ignored` writes a 4x frame.
    #[test]
    #[ignore]
    fn dump_preview() {
        let Ok(path) = std::env::var("PREVIEW_PPM") else { return };
        let mut buf = vec![0u8; W * H * 4];
        draw(40, &mut buf);
        let k = 4;
        let mut out = format!("P6 {} {} 255\n", W * k, H * k).into_bytes();
        for y in 0..H * k {
            for x in 0..W * k {
                let i = ((y / k) * W + x / k) * 4;
                out.extend_from_slice(&buf[i..i + 3]);
            }
        }
        std::fs::write(path, out).unwrap();
    }

    #[test]
    fn animates() {
        let mut a = vec![0u8; W * H * 4];
        let mut b = vec![0u8; W * H * 4];
        draw(0, &mut a);
        draw(30, &mut b);
        assert_ne!(a, b);
    }
}
