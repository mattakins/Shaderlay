//! Small GL helpers: the crop/downsample pass and the final composite.

use anyhow::{anyhow, Result};
use glow::HasContext;

use super::egl::GL_TEXTURE_EXTERNAL_OES;

const VERT: &str = r#"#version 300 es
out vec2 uv;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    uv = p;
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"#;

// Samples the captured screen (top-down) into a bottom-up GL texture.
// `crop` = (x, y, w, h) in normalized top-down capture coordinates.
const CROP_FRAG: &str = r#"#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES tex;
uniform vec4 crop;
in vec2 uv;
out vec4 color;
void main() {
    vec2 p = vec2(crop.x + uv.x * crop.z, crop.y + (1.0 - uv.y) * crop.w);
    color = vec4(texture(tex, p).rgb, 1.0);
}
"#;

const BLIT_FRAG: &str = r#"#version 300 es
precision highp float;
uniform sampler2D tex;
in vec2 uv;
out vec4 color;
void main() {
    color = vec4(texture(tex, uv).rgb, 1.0);
}
"#;

pub struct Program {
    pub program: glow::Program,
    pub tex: Option<glow::UniformLocation>,
    pub crop: Option<glow::UniformLocation>,
}

unsafe fn compile(gl: &glow::Context, frag: &str) -> Result<Program> {
    let program = gl.create_program().map_err(|e| anyhow!(e))?;
    for (kind, src) in [(glow::VERTEX_SHADER, VERT), (glow::FRAGMENT_SHADER, frag)] {
        let s = gl.create_shader(kind).map_err(|e| anyhow!(e))?;
        gl.shader_source(s, src);
        gl.compile_shader(s);
        if !gl.get_shader_compile_status(s) {
            return Err(anyhow!("shader compile: {}", gl.get_shader_info_log(s)));
        }
        gl.attach_shader(program, s);
        gl.delete_shader(s);
    }
    gl.link_program(program);
    if !gl.get_program_link_status(program) {
        return Err(anyhow!(
            "program link: {}",
            gl.get_program_info_log(program)
        ));
    }
    Ok(Program {
        program,
        tex: gl.get_uniform_location(program, "tex"),
        crop: gl.get_uniform_location(program, "crop"),
    })
}

/// A texture with a framebuffer attached, used as a render target.
pub struct Target {
    pub tex: glow::Texture,
    pub fbo: glow::Framebuffer,
    pub w: i32,
    pub h: i32,
}

impl Target {
    pub unsafe fn new(gl: &glow::Context, w: i32, h: i32) -> Result<Self> {
        let tex = gl.create_texture().map_err(|e| anyhow!(e))?;
        gl.bind_texture(glow::TEXTURE_2D, Some(tex));
        gl.tex_storage_2d(glow::TEXTURE_2D, 1, glow::RGBA8, w, h);
        for (p, v) in [
            (glow::TEXTURE_MIN_FILTER, glow::NEAREST),
            (glow::TEXTURE_MAG_FILTER, glow::NEAREST),
            (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE),
            (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE),
        ] {
            gl.tex_parameter_i32(glow::TEXTURE_2D, p, v as i32);
        }
        let fbo = gl.create_framebuffer().map_err(|e| anyhow!(e))?;
        gl.bind_framebuffer(glow::FRAMEBUFFER, Some(fbo));
        gl.framebuffer_texture_2d(
            glow::FRAMEBUFFER,
            glow::COLOR_ATTACHMENT0,
            glow::TEXTURE_2D,
            Some(tex),
            0,
        );
        let status = gl.check_framebuffer_status(glow::FRAMEBUFFER);
        gl.bind_framebuffer(glow::FRAMEBUFFER, None);
        if status != glow::FRAMEBUFFER_COMPLETE {
            gl.delete_framebuffer(fbo);
            gl.delete_texture(tex);
            return Err(anyhow!("framebuffer incomplete: {status:#x}"));
        }
        Ok(Self { tex, fbo, w, h })
    }

    pub unsafe fn delete(self, gl: &glow::Context) {
        gl.delete_framebuffer(self.fbo);
        gl.delete_texture(self.tex);
    }

    /// Read the rows into `buf` in the order they're stored (bottom row first in GL terms).
    pub unsafe fn read_into(&self, gl: &glow::Context, buf: &mut Vec<u8>) {
        buf.resize(self.w as usize * self.h as usize * 4, 0);
        gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(self.fbo));
        gl.pixel_store_i32(glow::PACK_ALIGNMENT, 1);
        gl.read_pixels(
            0,
            0,
            self.w,
            self.h,
            glow::RGBA,
            glow::UNSIGNED_BYTE,
            glow::PixelPackData::Slice(Some(buf)),
        );
        gl.bind_framebuffer(glow::READ_FRAMEBUFFER, None);
    }

    /// Read back as top-down RGBA rows.
    pub unsafe fn read_top_down(&self, gl: &glow::Context) -> Vec<u8> {
        let (w, h) = (self.w as usize, self.h as usize);
        let mut buf = vec![0u8; w * h * 4];
        gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(self.fbo));
        gl.pixel_store_i32(glow::PACK_ALIGNMENT, 1);
        gl.read_pixels(
            0,
            0,
            self.w,
            self.h,
            glow::RGBA,
            glow::UNSIGNED_BYTE,
            glow::PixelPackData::Slice(Some(&mut buf)),
        );
        gl.bind_framebuffer(glow::READ_FRAMEBUFFER, None);
        let row = w * 4;
        let mut out = vec![0u8; buf.len()];
        for y in 0..h {
            out[y * row..(y + 1) * row].copy_from_slice(&buf[(h - 1 - y) * row..(h - y) * row]);
        }
        out
    }
}

pub struct Gfx {
    crop: Program,
    blit: Program,
    vao: glow::VertexArray,
}

impl Gfx {
    pub unsafe fn new(gl: &glow::Context) -> Result<Self> {
        Ok(Self {
            crop: compile(gl, CROP_FRAG)?,
            blit: compile(gl, BLIT_FRAG)?,
            vao: gl.create_vertex_array().map_err(|e| anyhow!(e))?,
        })
    }

    unsafe fn reset_state(&self, gl: &glow::Context) {
        gl.disable(glow::BLEND);
        gl.disable(glow::SCISSOR_TEST);
        gl.disable(glow::DEPTH_TEST);
        gl.disable(glow::CULL_FACE);
        gl.color_mask(true, true, true, true);
        gl.bind_vertex_array(Some(self.vao));
        gl.active_texture(glow::TEXTURE0);
        // The filter chain leaves sampler objects bound; they'd override our filtering.
        gl.bind_sampler(0, None);
    }

    pub unsafe fn delete(&self, gl: &glow::Context) {
        gl.delete_program(self.crop.program);
        gl.delete_program(self.blit.program);
        gl.delete_vertex_array(self.vao);
    }

    /// Draw `crop` (normalized, top-down) of the external capture texture into `dst`.
    pub unsafe fn crop(
        &self,
        gl: &glow::Context,
        src: glow::Texture,
        crop: [f32; 4],
        dst: &Target,
    ) {
        self.reset_state(gl);
        gl.bind_framebuffer(glow::FRAMEBUFFER, Some(dst.fbo));
        gl.viewport(0, 0, dst.w, dst.h);
        gl.use_program(Some(self.crop.program));
        gl.bind_texture(GL_TEXTURE_EXTERNAL_OES, Some(src));
        gl.uniform_1_i32(self.crop.tex.as_ref(), 0);
        gl.uniform_4_f32(self.crop.crop.as_ref(), crop[0], crop[1], crop[2], crop[3]);
        gl.draw_arrays(glow::TRIANGLES, 0, 3);
        gl.bind_texture(GL_TEXTURE_EXTERNAL_OES, None);
    }

    /// Clear the bound window and draw `src` into `rect` (top-down screen coordinates).
    pub unsafe fn composite(
        &self,
        gl: &glow::Context,
        src: Option<glow::Texture>,
        window: (i32, i32),
        rect: crate::layout::Rect,
        clear: [f32; 4],
        linear: bool,
    ) {
        self.reset_state(gl);
        gl.bind_framebuffer(glow::FRAMEBUFFER, None);
        gl.viewport(0, 0, window.0, window.1);
        gl.clear_color(clear[0], clear[1], clear[2], clear[3]);
        gl.clear(glow::COLOR_BUFFER_BIT);
        let Some(src) = src else { return };
        gl.viewport(rect.x, window.1 - rect.y - rect.h, rect.w, rect.h);
        gl.use_program(Some(self.blit.program));
        gl.bind_texture(glow::TEXTURE_2D, Some(src));
        let f = if linear { glow::LINEAR } else { glow::NEAREST } as i32;
        gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MIN_FILTER, f);
        gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MAG_FILTER, f);
        gl.uniform_1_i32(self.blit.tex.as_ref(), 0);
        gl.draw_arrays(glow::TRIANGLES, 0, 3);
    }
}

/// Create an external texture for an imported capture buffer.
pub unsafe fn external_texture(gl: &glow::Context) -> Result<glow::Texture> {
    let tex = gl.create_texture().map_err(|e| anyhow!(e))?;
    gl.bind_texture(GL_TEXTURE_EXTERNAL_OES, Some(tex));
    for (p, v) in [
        (glow::TEXTURE_MIN_FILTER, glow::NEAREST),
        (glow::TEXTURE_MAG_FILTER, glow::NEAREST),
        (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE),
        (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE),
    ] {
        gl.tex_parameter_i32(GL_TEXTURE_EXTERNAL_OES, p, v as i32);
    }
    Ok(tex)
}
