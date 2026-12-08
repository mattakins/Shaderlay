//! Times librashader presets on this device's GPU, offscreen: GLES (as the app runs them) and
//! Vulkan, at the same input and output sizes. Answers whether a Vulkan backend would draw the
//! same shader faster.
//!
//! Usage: shaderbench <preset.slangp> [in WxH] [out WxH] [frames]
//! Defaults: 160x144 in (a Game Boy), 1080x972 out (6.75x on a Retroid Pocket Classic), 300 frames.

use anyhow::{anyhow, Context, Result};
use librashader::presets::{ShaderFeatures, ShaderPreset};
use std::time::Instant;

const WARMUP: usize = 30;

fn features() -> ShaderFeatures {
    ShaderFeatures::ORIGINAL_ASPECT_UNIFORMS | ShaderFeatures::FRAMETIME_UNIFORMS | ShaderFeatures::SENSOR_UNIFORMS
}

fn size(arg: Option<&String>, default: (u32, u32)) -> (u32, u32) {
    arg.and_then(|s| {
        let (w, h) = s.split_once('x')?;
        Some((w.parse().ok()?, h.parse().ok()?))
    })
    .unwrap_or(default)
}

/// A test image: varied colors so no shader takes a uniform-input shortcut.
fn pattern(w: u32, h: u32) -> Vec<u8> {
    let mut px = Vec::with_capacity((w * h * 4) as usize);
    for y in 0..h {
        for x in 0..w {
            px.extend_from_slice(&[(x * 7 + y * 3) as u8, (x * 13 ^ y * 5) as u8, (x * y) as u8, 255]);
        }
    }
    px
}

struct Timing {
    load_ms: f64,
    frame_ms: f64,
}

fn main() -> Result<()> {
    let args: Vec<String> = std::env::args().collect();
    let preset = args.get(1).context("usage: shaderbench <preset.slangp> [in WxH] [out WxH] [frames]")?;
    let input = size(args.get(2), (160, 144));
    let output = size(args.get(3), (1080, 972));
    let frames: usize = args.get(4).and_then(|s| s.parse().ok()).unwrap_or(300);
    let name = std::path::Path::new(preset).file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();

    let report = |api: &str, r: Result<Timing>| match r {
        Ok(t) => println!(
            "{name}\t{api}\t{:.2} ms/frame\t({:.0} fps max)\tload {:.0} ms",
            t.frame_ms,
            1000.0 / t.frame_ms,
            t.load_ms
        ),
        Err(e) => println!("{name}\t{api}\tfailed: {e:#}"),
    };
    report("gles", gles::run(preset, input, output, frames));
    report("vulkan", vulkan::run(preset, input, output, frames));
    Ok(())
}

mod gles {
    use super::*;
    use glow::HasContext;
    use khronos_egl as egl;
    use librashader::runtime::gl::{FilterChain, FilterChainOptions, GLImage};
    use librashader::runtime::{Size, Viewport};
    use std::ffi::c_void;
    use std::sync::Arc;

    pub fn run(preset: &str, (iw, ih): (u32, u32), (ow, oh): (u32, u32), frames: usize) -> Result<Timing> {
        let egl = egl::Instance::new(egl::Static);
        let display = unsafe { egl.get_display(egl::DEFAULT_DISPLAY) }.ok_or_else(|| anyhow!("no EGL display"))?;
        egl.initialize(display).context("eglInitialize")?;
        let attribs = [
            egl::RENDERABLE_TYPE, egl::OPENGL_ES3_BIT, egl::SURFACE_TYPE, egl::PBUFFER_BIT,
            egl::RED_SIZE, 8, egl::GREEN_SIZE, 8, egl::BLUE_SIZE, 8, egl::ALPHA_SIZE, 8, egl::NONE,
        ];
        let config = egl.choose_first_config(display, &attribs)?.ok_or_else(|| anyhow!("no ES3 config"))?;
        egl.bind_api(egl::OPENGL_ES_API)?;
        let context = egl.create_context(display, config, None, &[egl::CONTEXT_CLIENT_VERSION, 3, egl::NONE])?;
        let pbuffer = egl.create_pbuffer_surface(display, config, &[egl::WIDTH, 1, egl::HEIGHT, 1, egl::NONE])?;
        egl.make_current(display, Some(pbuffer), Some(pbuffer), Some(context))?;
        let gl = Arc::new(unsafe {
            glow::Context::from_loader_function(|name| {
                if let Some(f) = egl.get_proc_address(name) {
                    return f as *const c_void;
                }
                let c = std::ffi::CString::new(name).unwrap();
                libc::dlsym(libc::RTLD_DEFAULT, c.as_ptr()) as *const c_void
            })
        });

        unsafe {
            let texture = |w: u32, h: u32, data: Option<&[u8]>| -> Result<glow::Texture> {
                let t = gl.create_texture().map_err(|e| anyhow!(e))?;
                gl.bind_texture(glow::TEXTURE_2D, Some(t));
                gl.tex_image_2d(
                    glow::TEXTURE_2D, 0, glow::RGBA8 as i32, w as i32, h as i32, 0,
                    glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(data),
                );
                gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MIN_FILTER, glow::NEAREST as i32);
                gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MAG_FILTER, glow::NEAREST as i32);
                Ok(t)
            };
            let input = texture(iw, ih, Some(&pattern(iw, ih)))?;
            let output = texture(ow, oh, None)?;

            let t0 = Instant::now();
            let parsed = ShaderPreset::try_parse(preset, features()).map_err(|e| anyhow!("{e}"))?;
            // The app's order: GLSL 300 ES, then 310, then 320 for presets that need more.
            let mut chain = None;
            let mut last = None;
            for glsl_version in [300u16, 310, 320] {
                let options = FilterChainOptions { glsl_version, use_dsa: false, force_no_mipmaps: false, disable_cache: true };
                match FilterChain::load_from_preset(parsed.clone(), gl.clone(), Some(&options)) {
                    Ok(c) => {
                        chain = Some(c);
                        break;
                    }
                    Err(e) => last = Some(e),
                }
            }
            let mut chain = chain.ok_or_else(|| anyhow!("{}", last.map(|e| e.to_string()).unwrap_or_default()))?;
            gl.finish();
            let load_ms = t0.elapsed().as_secs_f64() * 1000.0;

            let src = GLImage { handle: Some(input), format: glow::RGBA8, size: Size::new(iw, ih) };
            let dst = GLImage { handle: Some(output), format: glow::RGBA8, size: Size::new(ow, oh) };
            let viewport = Viewport::new_render_target_sized_origin(&dst, None).map_err(|e| anyhow!("{e:?}"))?;
            let mut start = Instant::now();
            for i in 0..WARMUP + frames {
                chain.frame(&src, &viewport, i, None).map_err(|e| anyhow!("{e}"))?;
                gl.flush();
                if i + 1 == WARMUP {
                    gl.finish();
                    start = Instant::now();
                }
            }
            gl.finish();
            let frame_ms = start.elapsed().as_secs_f64() * 1000.0 / frames as f64;
            drop(chain);
            let _ = egl.make_current(display, None, None, None);
            let _ = egl.destroy_surface(display, pbuffer);
            let _ = egl.destroy_context(display, context);
            Ok(Timing { load_ms, frame_ms })
        }
    }
}

mod vulkan {
    use super::*;
    use ash::vk;
    use librashader::runtime::vk::{FilterChain, FilterChainOptions, VulkanImage};
    use librashader::runtime::{Size, Viewport};

    const FORMAT: vk::Format = vk::Format::R8G8B8A8_UNORM;
    const IN_FLIGHT: usize = 3;

    struct Image {
        image: vk::Image,
        memory: vk::DeviceMemory,
    }

    unsafe fn image(
        device: &ash::Device,
        mem: &vk::PhysicalDeviceMemoryProperties,
        (w, h): (u32, u32),
        usage: vk::ImageUsageFlags,
    ) -> Result<Image> {
        let info = vk::ImageCreateInfo::default()
            .image_type(vk::ImageType::TYPE_2D)
            .format(FORMAT)
            .extent(vk::Extent3D { width: w, height: h, depth: 1 })
            .mip_levels(1)
            .array_layers(1)
            .samples(vk::SampleCountFlags::TYPE_1)
            .tiling(vk::ImageTiling::OPTIMAL)
            .usage(usage)
            .initial_layout(vk::ImageLayout::UNDEFINED);
        let image = device.create_image(&info, None)?;
        let req = device.get_image_memory_requirements(image);
        let index = (0..mem.memory_type_count)
            .find(|&i| {
                req.memory_type_bits & (1 << i) != 0
                    && mem.memory_types[i as usize].property_flags.contains(vk::MemoryPropertyFlags::DEVICE_LOCAL)
            })
            .context("no device-local memory")?;
        let memory = device.allocate_memory(&vk::MemoryAllocateInfo::default().allocation_size(req.size).memory_type_index(index), None)?;
        device.bind_image_memory(image, memory, 0)?;
        Ok(Image { image, memory })
    }

    fn barrier(image: vk::Image, from: vk::ImageLayout, to: vk::ImageLayout) -> vk::ImageMemoryBarrier<'static> {
        vk::ImageMemoryBarrier::default()
            .image(image)
            .old_layout(from)
            .new_layout(to)
            .src_access_mask(vk::AccessFlags::MEMORY_WRITE)
            .dst_access_mask(vk::AccessFlags::MEMORY_READ | vk::AccessFlags::MEMORY_WRITE)
            .subresource_range(vk::ImageSubresourceRange {
                aspect_mask: vk::ImageAspectFlags::COLOR,
                base_mip_level: 0,
                level_count: 1,
                base_array_layer: 0,
                layer_count: 1,
            })
    }

    pub fn run(preset: &str, input: (u32, u32), output: (u32, u32), frames: usize) -> Result<Timing> {
        unsafe {
            let entry = ash::Entry::load().context("load libvulkan")?;
            let app = vk::ApplicationInfo::default().api_version(vk::API_VERSION_1_1);
            let instance = entry.create_instance(&vk::InstanceCreateInfo::default().application_info(&app), None)?;
            let phys = instance.enumerate_physical_devices()?.into_iter().next().context("no Vulkan GPU")?;
            let family = instance
                .get_physical_device_queue_family_properties(phys)
                .iter()
                .position(|q| q.queue_flags.contains(vk::QueueFlags::GRAPHICS))
                .context("no graphics queue")? as u32;
            let priority = [1.0f32];
            let queues = [vk::DeviceQueueCreateInfo::default().queue_family_index(family).queue_priorities(&priority)];
            let device = instance.create_device(phys, &vk::DeviceCreateInfo::default().queue_create_infos(&queues), None)?;
            let queue = device.get_device_queue(family, 0);
            let mem = instance.get_physical_device_memory_properties(phys);

            let src = image(&device, &mem, input, vk::ImageUsageFlags::SAMPLED | vk::ImageUsageFlags::TRANSFER_DST)?;
            let dst = image(
                &device, &mem, output,
                vk::ImageUsageFlags::COLOR_ATTACHMENT | vk::ImageUsageFlags::SAMPLED | vk::ImageUsageFlags::TRANSFER_SRC,
            )?;

            let pool = device.create_command_pool(
                &vk::CommandPoolCreateInfo::default()
                    .queue_family_index(family)
                    .flags(vk::CommandPoolCreateFlags::RESET_COMMAND_BUFFER),
                None,
            )?;
            let cmds = device.allocate_command_buffers(
                &vk::CommandBufferAllocateInfo::default()
                    .command_pool(pool)
                    .level(vk::CommandBufferLevel::PRIMARY)
                    .command_buffer_count(IN_FLIGHT as u32 + 1),
            )?;
            let fences = (0..IN_FLIGHT)
                .map(|_| device.create_fence(&vk::FenceCreateInfo::default().flags(vk::FenceCreateFlags::SIGNALED), None))
                .collect::<Result<Vec<_>, _>>()?;

            // Fill the input with a color and put both images in the layouts librashader expects.
            let setup = cmds[IN_FLIGHT];
            device.begin_command_buffer(setup, &vk::CommandBufferBeginInfo::default())?;
            let range = [vk::ImageSubresourceRange {
                aspect_mask: vk::ImageAspectFlags::COLOR,
                base_mip_level: 0,
                level_count: 1,
                base_array_layer: 0,
                layer_count: 1,
            }];
            device.cmd_pipeline_barrier(
                setup, vk::PipelineStageFlags::TOP_OF_PIPE, vk::PipelineStageFlags::TRANSFER, vk::DependencyFlags::empty(), &[], &[],
                &[barrier(src.image, vk::ImageLayout::UNDEFINED, vk::ImageLayout::TRANSFER_DST_OPTIMAL)],
            );
            device.cmd_clear_color_image(
                setup, src.image, vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                &vk::ClearColorValue { float32: [0.3, 0.6, 0.4, 1.0] }, &range,
            );
            device.cmd_pipeline_barrier(
                setup, vk::PipelineStageFlags::TRANSFER, vk::PipelineStageFlags::ALL_COMMANDS, vk::DependencyFlags::empty(), &[], &[],
                &[
                    barrier(src.image, vk::ImageLayout::TRANSFER_DST_OPTIMAL, vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL),
                    barrier(dst.image, vk::ImageLayout::UNDEFINED, vk::ImageLayout::COLOR_ATTACHMENT_OPTIMAL),
                ],
            );
            device.end_command_buffer(setup)?;
            device.queue_submit(queue, &[vk::SubmitInfo::default().command_buffers(&[setup])], vk::Fence::null())?;
            device.queue_wait_idle(queue)?;

            let t0 = Instant::now();
            let options = FilterChainOptions {
                frames_in_flight: IN_FLIGHT as u32,
                force_no_mipmaps: false,
                use_dynamic_rendering: false,
                disable_cache: true,
            };
            let mut chain = FilterChain::load_from_path(preset, features(), (phys, instance.clone(), device.clone(), queue), Some(&options))
                .map_err(|e| anyhow!("{e}"))?;
            let load_ms = t0.elapsed().as_secs_f64() * 1000.0;

            let input_image = VulkanImage { image: src.image, size: Size::new(input.0, input.1), format: FORMAT };
            let output_image = VulkanImage { image: dst.image, size: Size::new(output.0, output.1), format: FORMAT };
            let viewport = Viewport::new_render_target_sized_origin(output_image, None).map_err(|e| anyhow!("{e:?}"))?;

            let mut start = Instant::now();
            for i in 0..WARMUP + frames {
                let k = i % IN_FLIGHT;
                device.wait_for_fences(&[fences[k]], true, u64::MAX)?;
                device.reset_fences(&[fences[k]])?;
                let cmd = cmds[k];
                device.reset_command_buffer(cmd, vk::CommandBufferResetFlags::empty())?;
                device.begin_command_buffer(cmd, &vk::CommandBufferBeginInfo::default())?;
                chain.frame(&input_image, &viewport, cmd, i, None).map_err(|e| anyhow!("{e}"))?;
                device.end_command_buffer(cmd)?;
                device.queue_submit(queue, &[vk::SubmitInfo::default().command_buffers(&[cmd])], fences[k])?;
                if i + 1 == WARMUP {
                    device.queue_wait_idle(queue)?;
                    start = Instant::now();
                }
            }
            device.queue_wait_idle(queue)?;
            let frame_ms = start.elapsed().as_secs_f64() * 1000.0 / frames as f64;

            drop(chain);
            device.device_wait_idle()?;
            for f in fences {
                device.destroy_fence(f, None);
            }
            device.destroy_command_pool(pool, None);
            for i in [src, dst] {
                device.destroy_image(i.image, None);
                device.free_memory(i.memory, None);
            }
            device.destroy_device(None);
            instance.destroy_instance(None);
            Ok(Timing { load_ms, frame_ms })
        }
    }
}
