//! EGL context, window surfaces, and zero-copy import of capture buffers.

use anyhow::{anyhow, Context as _, Result};
use khronos_egl as egl;
use std::ffi::c_void;

type GetNativeClientBuffer = unsafe extern "C" fn(*const c_void) -> *mut c_void;
type CreateImageKhr =
    unsafe extern "C" fn(*mut c_void, *mut c_void, u32, *mut c_void, *const i32) -> *mut c_void;
type DestroyImageKhr = unsafe extern "C" fn(*mut c_void, *mut c_void) -> u32;
type ImageTargetTexture = unsafe extern "C" fn(u32, *mut c_void);

const EGL_NATIVE_BUFFER_ANDROID: u32 = 0x3140;
const EGL_IMAGE_PRESERVED_KHR: i32 = 0x30D2;
pub const GL_TEXTURE_EXTERNAL_OES: u32 = 0x8D65;

pub struct Egl {
    pub egl: egl::Instance<egl::Static>,
    pub display: egl::Display,
    pub config: egl::Config,
    pub context: egl::Context,
    pbuffer: egl::Surface,
    get_native_client_buffer: GetNativeClientBuffer,
    create_image: CreateImageKhr,
    destroy_image: DestroyImageKhr,
    image_target_texture: ImageTargetTexture,
}

pub struct EglImage(*mut c_void);

impl Egl {
    pub fn new() -> Result<Self> {
        let egl = egl::Instance::new(egl::Static);
        let display = unsafe { egl.get_display(egl::DEFAULT_DISPLAY) }
            .ok_or_else(|| anyhow!("no EGL display"))?;
        egl.initialize(display).context("eglInitialize")?;

        let attribs = [
            egl::RENDERABLE_TYPE,
            egl::OPENGL_ES3_BIT,
            egl::SURFACE_TYPE,
            egl::WINDOW_BIT | egl::PBUFFER_BIT,
            egl::RED_SIZE,
            8,
            egl::GREEN_SIZE,
            8,
            egl::BLUE_SIZE,
            8,
            egl::ALPHA_SIZE,
            8,
            egl::DEPTH_SIZE,
            0,
            egl::STENCIL_SIZE,
            0,
            egl::NONE,
        ];
        let config = egl
            .choose_first_config(display, &attribs)
            .context("eglChooseConfig")?
            .ok_or_else(|| anyhow!("no RGBA8888 ES3 EGL config"))?;

        egl.bind_api(egl::OPENGL_ES_API).context("eglBindAPI")?;
        let context = egl
            .create_context(
                display,
                config,
                None,
                &[egl::CONTEXT_CLIENT_VERSION, 3, egl::NONE],
            )
            .context("eglCreateContext")?;
        let pbuffer = egl
            .create_pbuffer_surface(display, config, &[egl::WIDTH, 1, egl::HEIGHT, 1, egl::NONE])
            .context("eglCreatePbufferSurface")?;

        let proc = |name: &str| -> Result<*const c_void> {
            egl.get_proc_address(name)
                .map(|f| f as *const c_void)
                .ok_or_else(|| anyhow!("missing {name}"))
        };
        unsafe {
            let s = Self {
                get_native_client_buffer: std::mem::transmute(proc(
                    "eglGetNativeClientBufferANDROID",
                )?),
                create_image: std::mem::transmute(proc("eglCreateImageKHR")?),
                destroy_image: std::mem::transmute(proc("eglDestroyImageKHR")?),
                image_target_texture: std::mem::transmute(proc("glEGLImageTargetTexture2DOES")?),
                egl,
                display,
                config,
                context,
                pbuffer,
            };
            s.make_current(None)?;
            Ok(s)
        }
    }

    /// Make the context current on `surface`, or on the offscreen pbuffer.
    pub fn make_current(&self, surface: Option<egl::Surface>) -> Result<()> {
        let s = surface.unwrap_or(self.pbuffer);
        self.egl
            .make_current(self.display, Some(s), Some(s), Some(self.context))
            .context("eglMakeCurrent")
    }

    pub fn create_window_surface(&self, window: *mut c_void) -> Result<egl::Surface> {
        unsafe {
            self.egl
                .create_window_surface(self.display, self.config, window as _, None)
                .context("eglCreateWindowSurface")
        }
    }

    pub fn destroy_surface(&self, s: egl::Surface) {
        let _ = self.egl.destroy_surface(self.display, s);
    }

    pub fn swap(&self, s: egl::Surface) -> Result<()> {
        self.egl
            .swap_buffers(self.display, s)
            .context("eglSwapBuffers")
    }

    pub fn load_gl(&self) -> glow::Context {
        unsafe {
            glow::Context::from_loader_function(|name| {
                if let Some(f) = self.egl.get_proc_address(name) {
                    return f as *const c_void;
                }
                let c = std::ffi::CString::new(name).unwrap();
                libc::dlsym(libc::RTLD_DEFAULT, c.as_ptr()) as *const c_void
            })
        }
    }

    /// Wrap an `AHardwareBuffer` as an EGLImage without copying.
    pub fn import(&self, buffer: *const c_void) -> Result<EglImage> {
        unsafe {
            let client = (self.get_native_client_buffer)(buffer);
            if client.is_null() {
                return Err(anyhow!("eglGetNativeClientBufferANDROID failed"));
            }
            let attribs = [EGL_IMAGE_PRESERVED_KHR, 1, egl::NONE];
            let image = (self.create_image)(
                self.display.as_ptr(),
                std::ptr::null_mut(),
                EGL_NATIVE_BUFFER_ANDROID,
                client,
                attribs.as_ptr(),
            );
            if image.is_null() {
                return Err(anyhow!("eglCreateImageKHR failed"));
            }
            Ok(EglImage(image))
        }
    }

    /// Attach `image` to the external texture currently bound to `GL_TEXTURE_EXTERNAL_OES`.
    pub fn bind_image(&self, image: &EglImage) {
        unsafe { (self.image_target_texture)(GL_TEXTURE_EXTERNAL_OES, image.0) }
    }

    pub fn destroy_image(&self, image: EglImage) {
        unsafe {
            (self.destroy_image)(self.display.as_ptr(), image.0);
        }
    }
}

impl Drop for Egl {
    fn drop(&mut self) {
        let _ = self.egl.make_current(self.display, None, None, None);
        let _ = self.egl.destroy_surface(self.display, self.pbuffer);
        let _ = self.egl.destroy_context(self.display, self.context);
        let _ = self.egl.release_thread();
    }
}
