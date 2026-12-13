use std::ffi::{CStr, CString};
use std::sync::Mutex;

use ash::vk;

use crate::renderer::probe::{is_software_name, VulkanDeviceKind, VulkanProbeInfo};

/// Clamps requested surface dimensions into the Vulkan surface's valid `[min, max]` extent range.
/// Returns `None` if the surface is collapsed (`0x0`), preventing `VK_ERROR_INITIALIZATION_FAILED`.
pub fn clamp_swapchain_extent(
    current: vk::Extent2D,
    min: vk::Extent2D,
    max: vk::Extent2D,
    requested_w: u32,
    requested_h: u32,
) -> Option<vk::Extent2D> {
    if requested_w == 0 || requested_h == 0 {
        return None;
    }
    let (w, h) = if current.width != u32::MAX && current.height != u32::MAX {
        (current.width, current.height)
    } else {
        (
            requested_w.clamp(min.width.max(1), max.width.max(1)),
            requested_h.clamp(min.height.max(1), max.height.max(1)),
        )
    };
    if w == 0 || h == 0 {
        None
    } else {
        Some(vk::Extent2D { width: w, height: h })
    }
}

/// Dynamically probes `libvulkan.so` at runtime without linking against it at build time.
/// Safe on devices with missing, partial, or software-emulated Vulkan drivers.
pub fn probe_vulkan_driver() -> VulkanProbeInfo {
    let entry = match unsafe { ash::Entry::load() } {
        Ok(e) => e,
        Err(err) => {
            return VulkanProbeInfo {
                available: false,
                error: Some(format!("libvulkan.so load failed: {err}")),
                ..Default::default()
            };
        }
    };

    let inst_version = unsafe { entry.try_enumerate_instance_version() }
        .ok()
        .flatten()
        .unwrap_or(vk::API_VERSION_1_0);

    let inst_exts = unsafe { entry.enumerate_instance_extension_properties(None) }.unwrap_or_default();
    let has_surface_ext = inst_exts.iter().any(|e| {
        cstr_from_i8(&e.extension_name) == Some("VK_KHR_surface")
    });
    let has_android_surface_ext = inst_exts.iter().any(|e| {
        cstr_from_i8(&e.extension_name) == Some("VK_KHR_android_surface")
    });

    let app_name = CString::new("LibreCutProbe").unwrap();
    let engine_name = CString::new("LibreCutRS").unwrap();
    let app_info = vk::ApplicationInfo::default()
        .application_name(&app_name)
        .engine_name(&engine_name)
        .api_version(vk::API_VERSION_1_1);
    let create_info = vk::InstanceCreateInfo::default().application_info(&app_info);

    let instance = match unsafe { entry.create_instance(&create_info, None) } {
        Ok(inst) => inst,
        Err(err) => {
            return VulkanProbeInfo {
                available: false,
                api_major: vk::api_version_major(inst_version),
                api_minor: vk::api_version_minor(inst_version),
                api_patch: vk::api_version_patch(inst_version),
                has_android_surface_ext,
                error: Some(format!("vkCreateInstance failed: {err:?}")),
                ..Default::default()
            };
        }
    };

    let pdevs = unsafe { instance.enumerate_physical_devices() }.unwrap_or_default();
    let mut best: Option<(i32, VulkanProbeInfo)> = None;

    for pdev in pdevs {
        let props = unsafe { instance.get_physical_device_properties(pdev) };
        let qprops = unsafe { instance.get_physical_device_queue_family_properties(pdev) };
        let dev_exts = unsafe { instance.enumerate_device_extension_properties(pdev) }.unwrap_or_default();

        let has_graphics = qprops.iter().any(|q| q.queue_flags.contains(vk::QueueFlags::GRAPHICS));
        let has_compute = qprops.iter().any(|q| q.queue_flags.contains(vk::QueueFlags::COMPUTE));
        let has_swapchain = dev_exts.iter().any(|e| {
            cstr_from_i8(&e.extension_name) == Some("VK_KHR_swapchain")
        });

        let name = cstr_from_i8(&props.device_name)
            .unwrap_or("Unknown Vulkan GPU")
            .to_string();
        let kind = match props.device_type {
            vk::PhysicalDeviceType::DISCRETE_GPU => VulkanDeviceKind::DiscreteGpu,
            vk::PhysicalDeviceType::INTEGRATED_GPU => VulkanDeviceKind::IntegratedGpu,
            vk::PhysicalDeviceType::VIRTUAL_GPU => VulkanDeviceKind::VirtualGpu,
            vk::PhysicalDeviceType::CPU => VulkanDeviceKind::Cpu,
            _ => VulkanDeviceKind::Other,
        };
        let is_sw = kind == VulkanDeviceKind::Cpu || is_software_name(&name);
        let eff_api = props.api_version.min(inst_version);

        let info = VulkanProbeInfo {
            available: has_surface_ext && has_swapchain && has_graphics,
            api_major: vk::api_version_major(eff_api),
            api_minor: vk::api_version_minor(eff_api),
            api_patch: vk::api_version_patch(eff_api),
            driver_version: props.driver_version,
            vendor_id: props.vendor_id,
            device_id: props.device_id,
            device_name: name,
            device_kind: kind,
            has_graphics_queue: has_graphics,
            has_compute_queue: has_compute,
            has_swapchain_ext: has_swapchain,
            has_android_surface_ext,
            max_image_dimension_2d: props.limits.max_image_dimension2_d,
            is_software_renderer: is_sw,
            error: None,
        };

        let rank = match kind {
            VulkanDeviceKind::DiscreteGpu => 40,
            VulkanDeviceKind::IntegratedGpu => 30,
            VulkanDeviceKind::VirtualGpu => 15,
            VulkanDeviceKind::Other => 10,
            VulkanDeviceKind::Cpu => 0,
        } + if has_compute { 5 } else { 0 };

        if best.as_ref().map(|(r, _)| rank > *r).unwrap_or(true) {
            best = Some((rank, info));
        }
    }

    unsafe {
        instance.destroy_instance(None);
    }

    match best {
        Some((_, info)) => info,
        None => VulkanProbeInfo {
            available: false,
            api_major: vk::api_version_major(inst_version),
            api_minor: vk::api_version_minor(inst_version),
            api_patch: vk::api_version_patch(inst_version),
            error: Some("No Vulkan physical devices enumerated".to_string()),
            ..Default::default()
        },
    }
}

fn cstr_from_i8(buf: &[std::os::raw::c_char]) -> Option<&str> {
    let c = unsafe { CStr::from_ptr(buf.as_ptr()) };
    c.to_str().ok()
}

/// Validates SPIR-V magic word (`0x07230203`) and 4-byte alignment before feeding bytes to Vulkan.
pub fn validate_spirv_bytes(bytes: &[u8]) -> Result<Vec<u32>, String> {
    if bytes.len() < 20 || bytes.len() % 4 != 0 {
        return Err(format!("Invalid SPIR-V byte length: {}", bytes.len()));
    }
    let words: Vec<u32> = bytes
        .chunks_exact(4)
        .map(|c| u32::from_le_bytes([c[0], c[1], c[2], c[3]]))
        .collect();
    if words[0] != 0x0723_0203 {
        return Err(format!("Invalid SPIR-V magic: 0x{:08x}", words[0]));
    }
    Ok(words)
}

#[cfg(target_os = "android")]
mod android_vk {
    use super::*;
    use std::ffi::c_void;

    #[repr(C)]
    pub struct ANativeWindow {
        _private: [u8; 0],
    }

    #[link(name = "android")]
    extern "C" {
        pub fn ANativeWindow_fromSurface(env: *mut c_void, surface: *mut c_void) -> *mut ANativeWindow;
        pub fn ANativeWindow_release(window: *mut ANativeWindow);
    }

    struct SwapchainState {
        swapchain: vk::SwapchainKHR,
        images: Vec<vk::Image>,
        extent: vk::Extent2D,
        _format: vk::Format,
    }

    struct StagingBuffer {
        buffer: vk::Buffer,
        memory: vk::DeviceMemory,
        capacity: u64,
    }

    struct VulkanInner {
        epoch: u64,
        _entry: ash::Entry,
        instance: ash::Instance,
        surface_loader: ash::khr::surface::Instance,
        android_surface_loader: ash::khr::android_surface::Instance,
        swapchain_loader: ash::khr::swapchain::Device,
        physical_device: vk::PhysicalDevice,
        device: ash::Device,
        queue: vk::Queue,
        queue_family_index: u32,
        cmd_pool: vk::CommandPool,
        cmd_buffer: vk::CommandBuffer,
        image_available: vk::Semaphore,
        render_finished: vk::Semaphore,
        in_flight: vk::Fence,
        window: *mut ANativeWindow,
        surface: vk::SurfaceKHR,
        swapchain: Option<SwapchainState>,
        staging: Option<StagingBuffer>,
        composite_shader: Option<vk::ShaderModule>,
        transition_shader: Option<vk::ShaderModule>,
        compute_ds_layout: Option<vk::DescriptorSetLayout>,
        compute_pipeline_layout: Option<vk::PipelineLayout>,
        compute_pipeline: Option<vk::Pipeline>,
        device_name: String,
    }

    // Safety: VulkanInner is always accessed strictly under the session Mutex.
    unsafe impl Send for VulkanInner {}

    pub struct VulkanSurfaceSession {
        inner: Mutex<Option<VulkanInner>>,
    }

    impl VulkanSurfaceSession {
        pub fn new() -> Self {
            Self {
                inner: Mutex::new(None),
            }
        }

        pub fn epoch(&self) -> u64 {
            self.inner
                .lock()
                .ok()
                .and_then(|g| g.as_ref().map(|i| i.epoch))
                .unwrap_or(0)
        }

        pub fn attach_surface(
            &self,
            jni_env: *mut c_void,
            surface_obj: *mut c_void,
            width: u32,
            height: u32,
            composite_spv: Option<&[u8]>,
            transition_spv: Option<&[u8]>,
        ) -> Result<String, String> {
            let mut guard = self.inner.lock().map_err(|_| "Vulkan mutex poisoned".to_string())?;
            let next_epoch = guard.as_ref().map(|i| i.epoch + 1).unwrap_or(1);

            // Cleanly tear down any previous surface/swapchain before binding the new ANativeWindow
            if let Some(old) = guard.take() {
                teardown_inner(old);
            }

            if surface_obj.is_null() {
                return Err("Surface object is null".to_string());
            }

            let window = unsafe { ANativeWindow_fromSurface(jni_env, surface_obj) };
            if window.is_null() {
                return Err("ANativeWindow_fromSurface returned null".to_string());
            }

            let inner = init_inner(window, width, height, next_epoch, composite_spv, transition_spv)?;
            let name = inner.device_name.clone();
            *guard = Some(inner);
            Ok(name)
        }

        pub fn resize(&self, width: u32, height: u32) -> Result<bool, String> {
            let mut guard = self.inner.lock().map_err(|_| "Vulkan mutex poisoned".to_string())?;
            let Some(inner) = guard.as_mut() else {
                return Ok(false);
            };
            if width == 0 || height == 0 {
                unsafe {
                    let _ = inner.device.device_wait_idle();
                }
                destroy_swapchain_only(inner);
                return Ok(true);
            }
            rebuild_swapchain(inner, width, height)?;
            Ok(true)
        }

        /// Presents a composited RGBA8 frame onto the active Vulkan swapchain with
        /// automatic `VK_ERROR_OUT_OF_DATE_KHR` / `VK_SUBOPTIMAL_KHR` recovery.
        pub fn present_rgba(&self, src_width: u32, src_height: u32, rgba: &[u8]) -> Result<bool, String> {
            if src_width == 0 || src_height == 0 {
                return Ok(false);
            }
            let expected = (src_width as usize)
                .checked_mul(src_height as usize)
                .and_then(|n| n.checked_mul(4))
                .ok_or_else(|| "Frame dimensions overflow".to_string())?;
            if rgba.len() < expected {
                return Err("RGBA frame buffer smaller than dimensions".to_string());
            }

            let mut guard = self.inner.lock().map_err(|_| "Vulkan mutex poisoned".to_string())?;
            let Some(inner) = guard.as_mut() else {
                return Ok(false);
            };

            // Wait for any in-flight GPU work before touching staging memory, semaphore, or swapchain.
            unsafe {
                inner
                    .device
                    .wait_for_fences(&[inner.in_flight], true, 1_000_000_000)
                    .map_err(|e| format!("wait_for_fences failed: {e:?}"))?;
            }

            if inner.swapchain.is_none() {
                rebuild_swapchain(inner, src_width, src_height)?;
            }
            let Some(sc_extent) = inner.swapchain.as_ref().map(|s| s.extent) else {
                return Ok(false);
            };

            ensure_staging_buffer(inner, expected as u64)?;

            // Upload RGBA bytes into host-visible staging buffer
            let staging = inner.staging.as_ref().unwrap();
            unsafe {
                let ptr = inner
                    .device
                    .map_memory(staging.memory, 0, expected as u64, vk::MemoryMapFlags::empty())
                    .map_err(|e| format!("vkMapMemory failed: {e:?}"))?;
                std::ptr::copy_nonoverlapping(rgba.as_ptr(), ptr as *mut u8, expected);
                inner.device.unmap_memory(staging.memory);
            }

            // Acquire swapchain image (with 1x out-of-date rebuild retry)
            let acquire_res = unsafe {
                let sc = inner.swapchain.as_ref().unwrap().swapchain;
                inner.swapchain_loader.acquire_next_image(
                    sc,
                    500_000_000,
                    inner.image_available,
                    vk::Fence::null(),
                )
            };

            let (img_index, suboptimal) = match acquire_res {
                Ok(pair) => pair,
                Err(vk::Result::ERROR_OUT_OF_DATE_KHR) => {
                    rebuild_swapchain(inner, sc_extent.width, sc_extent.height)?;
                    return Ok(false);
                }
                Err(e) => return Err(format!("acquire_next_image failed: {e:?}")),
            };

            let (swapchain_handle, dst_image, copy_w, copy_h) = {
                let sc_state = inner.swapchain.as_ref().unwrap();
                (
                    sc_state.swapchain,
                    sc_state.images[img_index as usize],
                    src_width.min(sc_state.extent.width),
                    src_height.min(sc_state.extent.height),
                )
            };

            unsafe {
                inner
                    .device
                    .reset_command_buffer(inner.cmd_buffer, vk::CommandBufferResetFlags::empty())
                    .map_err(|e| format!("reset_command_buffer failed: {e:?}"))?;

                let begin = vk::CommandBufferBeginInfo::default()
                    .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT);
                inner
                    .device
                    .begin_command_buffer(inner.cmd_buffer, &begin)
                    .map_err(|e| format!("begin_command_buffer failed: {e:?}"))?;

                let subresource = vk::ImageSubresourceRange::default()
                    .aspect_mask(vk::ImageAspectFlags::COLOR)
                    .base_mip_level(0)
                    .level_count(1)
                    .base_array_layer(0)
                    .layer_count(1);

                // UNDEFINED -> TRANSFER_DST_OPTIMAL
                let to_dst = vk::ImageMemoryBarrier::default()
                    .old_layout(vk::ImageLayout::UNDEFINED)
                    .new_layout(vk::ImageLayout::TRANSFER_DST_OPTIMAL)
                    .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                    .dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                    .image(dst_image)
                    .subresource_range(subresource)
                    .src_access_mask(vk::AccessFlags::empty())
                    .dst_access_mask(vk::AccessFlags::TRANSFER_WRITE);
                inner.device.cmd_pipeline_barrier(
                    inner.cmd_buffer,
                    vk::PipelineStageFlags::TOP_OF_PIPE,
                    vk::PipelineStageFlags::TRANSFER,
                    vk::DependencyFlags::empty(),
                    &[],
                    &[],
                    &[to_dst],
                );

                let region = vk::BufferImageCopy::default()
                    .buffer_offset(0)
                    .buffer_row_length(src_width)
                    .buffer_image_height(src_height)
                    .image_subresource(
                        vk::ImageSubresourceLayers::default()
                            .aspect_mask(vk::ImageAspectFlags::COLOR)
                            .mip_level(0)
                            .base_array_layer(0)
                            .layer_count(1),
                    )
                    .image_offset(vk::Offset3D { x: 0, y: 0, z: 0 })
                    .image_extent(vk::Extent3D {
                        width: copy_w,
                        height: copy_h,
                        depth: 1,
                    });
                inner.device.cmd_copy_buffer_to_image(
                    inner.cmd_buffer,
                    inner.staging.as_ref().unwrap().buffer,
                    dst_image,
                    vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                    &[region],
                );

                // TRANSFER_DST_OPTIMAL -> PRESENT_SRC_KHR
                let to_present = vk::ImageMemoryBarrier::default()
                    .old_layout(vk::ImageLayout::TRANSFER_DST_OPTIMAL)
                    .new_layout(vk::ImageLayout::PRESENT_SRC_KHR)
                    .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                    .dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                    .image(dst_image)
                    .subresource_range(subresource)
                    .src_access_mask(vk::AccessFlags::TRANSFER_WRITE)
                    .dst_access_mask(vk::AccessFlags::empty());
                inner.device.cmd_pipeline_barrier(
                    inner.cmd_buffer,
                    vk::PipelineStageFlags::TRANSFER,
                    vk::PipelineStageFlags::BOTTOM_OF_PIPE,
                    vk::DependencyFlags::empty(),
                    &[],
                    &[],
                    &[to_present],
                );

                inner
                    .device
                    .end_command_buffer(inner.cmd_buffer)
                    .map_err(|e| format!("end_command_buffer failed: {e:?}"))?;

                let wait_sems = [inner.image_available];
                let wait_stages = [vk::PipelineStageFlags::TRANSFER];
                let cmd_bufs = [inner.cmd_buffer];
                let sig_sems = [inner.render_finished];
                let submit = vk::SubmitInfo::default()
                    .wait_semaphores(&wait_sems)
                    .wait_dst_stage_mask(&wait_stages)
                    .command_buffers(&cmd_bufs)
                    .signal_semaphores(&sig_sems);
                // Reset fence immediately before submit so earlier errors never deadlock future frames.
                inner
                    .device
                    .reset_fences(&[inner.in_flight])
                    .map_err(|e| format!("reset_fences failed: {e:?}"))?;
                inner
                    .device
                    .queue_submit(inner.queue, &[submit], inner.in_flight)
                    .map_err(|e| format!("queue_submit failed: {e:?}"))?;

                let swapchains = [swapchain_handle];
                let indices = [img_index];
                let present = vk::PresentInfoKHR::default()
                    .wait_semaphores(&sig_sems)
                    .swapchains(&swapchains)
                    .image_indices(&indices);
                let pres_res = inner.swapchain_loader.queue_present(inner.queue, &present);
                match pres_res {
                    Ok(sub) if sub || suboptimal => {
                        let _ = rebuild_swapchain(inner, sc_extent.width, sc_extent.height);
                    }
                    Err(vk::Result::ERROR_OUT_OF_DATE_KHR) | Err(vk::Result::SUBOPTIMAL_KHR) => {
                        let _ = rebuild_swapchain(inner, sc_extent.width, sc_extent.height);
                    }
                    Err(e) => return Err(format!("queue_present failed: {e:?}")),
                    Ok(_) => {}
                }
            }

            Ok(true)
        }

        /// Synchronously waits for Vulkan idle, destroys swapchain + surface, and releases
        /// `ANativeWindow` BEFORE returning from Android's `surfaceDestroyed` callback.
        pub fn destroy_surface(&self) {
            if let Ok(mut guard) = self.inner.lock() {
                if let Some(old) = guard.take() {
                    teardown_inner(old);
                }
            }
        }
    }

    impl Drop for VulkanSurfaceSession {
        fn drop(&mut self) {
            self.destroy_surface();
        }
    }

    fn init_inner(
        window: *mut ANativeWindow,
        width: u32,
        height: u32,
        epoch: u64,
        composite_spv: Option<&[u8]>,
        transition_spv: Option<&[u8]>,
    ) -> Result<VulkanInner, String> {
        let entry = match unsafe { ash::Entry::load() } {
            Ok(e) => e,
            Err(e) => {
                unsafe { ANativeWindow_release(window) };
                return Err(format!("Vulkan load: {e}"));
            }
        };
        let app_name = CString::new("LibreCutRS").unwrap();
        let engine_name = CString::new("LibreCutVulkan").unwrap();
        let app_info = vk::ApplicationInfo::default()
            .application_name(&app_name)
            .engine_name(&engine_name)
            .api_version(vk::API_VERSION_1_1);
        let exts = [
            ash::khr::surface::NAME.as_ptr(),
            ash::khr::android_surface::NAME.as_ptr(),
        ];
        let inst_ci = vk::InstanceCreateInfo::default()
            .application_info(&app_info)
            .enabled_extension_names(&exts);
        let instance = match unsafe { entry.create_instance(&inst_ci, None) } {
            Ok(inst) => inst,
            Err(e) => {
                unsafe { ANativeWindow_release(window) };
                return Err(format!("vkCreateInstance: {e:?}"));
            }
        };

        let surface_loader = ash::khr::surface::Instance::new(&entry, &instance);
        let android_surface_loader = ash::khr::android_surface::Instance::new(&entry, &instance);

        let surf_ci = vk::AndroidSurfaceCreateInfoKHR::default().window(window as *mut _);
        let surface = match unsafe { android_surface_loader.create_android_surface(&surf_ci, None) } {
            Ok(s) => s,
            Err(e) => {
                unsafe {
                    instance.destroy_instance(None);
                    ANativeWindow_release(window);
                }
                return Err(format!("create_android_surface: {e:?}"));
            }
        };

        let pdevs = unsafe { instance.enumerate_physical_devices() }.unwrap_or_default();
        let mut chosen: Option<(vk::PhysicalDevice, u32, String)> = None;
        for pdev in pdevs {
            let props = unsafe { instance.get_physical_device_properties(pdev) };
            let qprops = unsafe { instance.get_physical_device_queue_family_properties(pdev) };
            for (qi, qp) in qprops.iter().enumerate() {
                let supports_present = unsafe {
                    surface_loader
                        .get_physical_device_surface_support(pdev, qi as u32, surface)
                        .unwrap_or(false)
                };
                if supports_present && qp.queue_flags.contains(vk::QueueFlags::GRAPHICS) {
                    let name = cstr_from_i8(&props.device_name)
                        .unwrap_or("Vulkan GPU")
                        .to_string();
                    chosen = Some((pdev, qi as u32, name));
                    break;
                }
            }
            if chosen.is_some() {
                break;
            }
        }

        let Some((physical_device, queue_family_index, device_name)) = chosen else {
            unsafe {
                surface_loader.destroy_surface(surface, None);
                instance.destroy_instance(None);
                ANativeWindow_release(window);
            }
            return Err("No Vulkan device supports presenting to Android surface".to_string());
        };

        let priorities = [1.0f32];
        let qci = [vk::DeviceQueueCreateInfo::default()
            .queue_family_index(queue_family_index)
            .queue_priorities(&priorities)];
        let dev_exts = [ash::khr::swapchain::NAME.as_ptr()];
        let dci = vk::DeviceCreateInfo::default()
            .queue_create_infos(&qci)
            .enabled_extension_names(&dev_exts);
        let device = match unsafe { instance.create_device(physical_device, &dci, None) } {
            Ok(d) => d,
            Err(e) => {
                unsafe {
                    surface_loader.destroy_surface(surface, None);
                    instance.destroy_instance(None);
                    ANativeWindow_release(window);
                }
                return Err(format!("vkCreateDevice: {e:?}"));
            }
        };

        let queue = unsafe { device.get_device_queue(queue_family_index, 0) };
        let swapchain_loader = ash::khr::swapchain::Device::new(&instance, &device);

        let pool_ci = vk::CommandPoolCreateInfo::default()
            .queue_family_index(queue_family_index)
            .flags(vk::CommandPoolCreateFlags::RESET_COMMAND_BUFFER);
        let cmd_pool = match unsafe { device.create_command_pool(&pool_ci, None) } {
            Ok(p) => p,
            Err(e) => {
                unsafe {
                    device.destroy_device(None);
                    surface_loader.destroy_surface(surface, None);
                    instance.destroy_instance(None);
                    ANativeWindow_release(window);
                }
                return Err(format!("create_command_pool: {e:?}"));
            }
        };
        let alloc_ci = vk::CommandBufferAllocateInfo::default()
            .command_pool(cmd_pool)
            .level(vk::CommandBufferLevel::PRIMARY)
            .command_buffer_count(1);
        let cmd_buffer = match unsafe { device.allocate_command_buffers(&alloc_ci) } {
            Ok(bufs) if !bufs.is_empty() => bufs[0],
            Ok(_) => {
                unsafe {
                    device.destroy_command_pool(cmd_pool, None);
                    device.destroy_device(None);
                    surface_loader.destroy_surface(surface, None);
                    instance.destroy_instance(None);
                    ANativeWindow_release(window);
                }
                return Err("allocate_command_buffers returned empty list".to_string());
            }
            Err(e) => {
                unsafe {
                    device.destroy_command_pool(cmd_pool, None);
                    device.destroy_device(None);
                    surface_loader.destroy_surface(surface, None);
                    instance.destroy_instance(None);
                    ANativeWindow_release(window);
                }
                return Err(format!("allocate_command_buffers: {e:?}"));
            }
        };

        let sem_ci = vk::SemaphoreCreateInfo::default();
        let image_available = match unsafe { device.create_semaphore(&sem_ci, None) } {
            Ok(s) => s,
            Err(e) => {
                unsafe {
                    device.destroy_command_pool(cmd_pool, None);
                    device.destroy_device(None);
                    surface_loader.destroy_surface(surface, None);
                    instance.destroy_instance(None);
                    ANativeWindow_release(window);
                }
                return Err(format!("create_semaphore: {e:?}"));
            }
        };
        let render_finished = match unsafe { device.create_semaphore(&sem_ci, None) } {
            Ok(s) => s,
            Err(e) => {
                unsafe {
                    device.destroy_semaphore(image_available, None);
                    device.destroy_command_pool(cmd_pool, None);
                    device.destroy_device(None);
                    surface_loader.destroy_surface(surface, None);
                    instance.destroy_instance(None);
                    ANativeWindow_release(window);
                }
                return Err(format!("create_semaphore: {e:?}"));
            }
        };
        let fence_ci = vk::FenceCreateInfo::default().flags(vk::FenceCreateFlags::SIGNALED);
        let in_flight = match unsafe { device.create_fence(&fence_ci, None) } {
            Ok(f) => f,
            Err(e) => {
                unsafe {
                    device.destroy_semaphore(render_finished, None);
                    device.destroy_semaphore(image_available, None);
                    device.destroy_command_pool(cmd_pool, None);
                    device.destroy_device(None);
                    surface_loader.destroy_surface(surface, None);
                    instance.destroy_instance(None);
                    ANativeWindow_release(window);
                }
                return Err(format!("create_fence: {e:?}"));
            }
        };

        let composite_shader = composite_spv.and_then(|b| create_shader_module(&device, b).ok());
        let transition_shader = transition_spv.and_then(|b| create_shader_module(&device, b).ok());

        // Compile real Vulkan 1.1 compute pipeline from composite.comp.spv (bindings 0..4)
        let (compute_ds_layout, compute_pipeline_layout, compute_pipeline) =
            if let Some(module) = composite_shader {
                create_composite_compute_pipeline(&device, module).unwrap_or((None, None, None))
            } else {
                (None, None, None)
            };

        let mut inner = VulkanInner {
            epoch,
            _entry: entry,
            instance,
            surface_loader,
            android_surface_loader,
            swapchain_loader,
            physical_device,
            device,
            queue,
            queue_family_index,
            cmd_pool,
            cmd_buffer,
            image_available,
            render_finished,
            in_flight,
            window,
            surface,
            swapchain: None,
            staging: None,
            composite_shader,
            transition_shader,
            compute_ds_layout,
            compute_pipeline_layout,
            compute_pipeline,
            device_name,
        };

        if width > 0 && height > 0 {
            if let Err(e) = rebuild_swapchain(&mut inner, width, height) {
                teardown_inner(inner);
                return Err(e);
            }
        }
        Ok(inner)
    }

    fn create_shader_module(device: &ash::Device, bytes: &[u8]) -> Result<vk::ShaderModule, String> {
        let words = validate_spirv_bytes(bytes)?;
        let ci = vk::ShaderModuleCreateInfo::default().code(&words);
        unsafe { device.create_shader_module(&ci, None) }
            .map_err(|e| format!("create_shader_module: {e:?}"))
    }

    fn create_composite_compute_pipeline(
        device: &ash::Device,
        module: vk::ShaderModule,
    ) -> Result<(Option<vk::DescriptorSetLayout>, Option<vk::PipelineLayout>, Option<vk::Pipeline>), String> {
        let bindings = [
            vk::DescriptorSetLayoutBinding::default()
                .binding(0)
                .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::COMPUTE),
            vk::DescriptorSetLayoutBinding::default()
                .binding(1)
                .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::COMPUTE),
            vk::DescriptorSetLayoutBinding::default()
                .binding(2)
                .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::COMPUTE),
            vk::DescriptorSetLayoutBinding::default()
                .binding(3)
                .descriptor_type(vk::DescriptorType::STORAGE_IMAGE)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::COMPUTE),
            vk::DescriptorSetLayoutBinding::default()
                .binding(4)
                .descriptor_type(vk::DescriptorType::UNIFORM_BUFFER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::COMPUTE),
        ];
        let dsl_ci = vk::DescriptorSetLayoutCreateInfo::default().bindings(&bindings);
        let dsl = unsafe { device.create_descriptor_set_layout(&dsl_ci, None) }
            .map_err(|e| format!("create_descriptor_set_layout: {e:?}"))?;
        let set_layouts = [dsl];
        let pl_ci = vk::PipelineLayoutCreateInfo::default().set_layouts(&set_layouts);
        let pl = match unsafe { device.create_pipeline_layout(&pl_ci, None) } {
            Ok(p) => p,
            Err(e) => {
                unsafe { device.destroy_descriptor_set_layout(dsl, None) };
                return Err(format!("create_pipeline_layout: {e:?}"));
            }
        };
        let entry_name = CString::new("main").unwrap();
        let stage = vk::PipelineShaderStageCreateInfo::default()
            .stage(vk::ShaderStageFlags::COMPUTE)
            .module(module)
            .name(&entry_name);
        let cp_ci = [vk::ComputePipelineCreateInfo::default()
            .stage(stage)
            .layout(pl)];
        let pipeline = match unsafe {
            device.create_compute_pipelines(vk::PipelineCache::null(), &cp_ci, None)
        } {
            Ok(pipes) => pipes.into_iter().next(),
            Err((pipes, e)) => {
                for p in pipes {
                    if p != vk::Pipeline::null() {
                        unsafe { device.destroy_pipeline(p, None) };
                    }
                }
                unsafe {
                    device.destroy_pipeline_layout(pl, None);
                    device.destroy_descriptor_set_layout(dsl, None);
                }
                return Err(format!("create_compute_pipelines: {e:?}"));
            }
        };
        Ok((Some(dsl), Some(pl), pipeline))
    }

    fn rebuild_swapchain(inner: &mut VulkanInner, req_w: u32, req_h: u32) -> Result<(), String> {
        unsafe {
            let _ = inner.device.device_wait_idle();
        }
        let caps = unsafe {
            inner
                .surface_loader
                .get_physical_device_surface_capabilities(inner.physical_device, inner.surface)
        }
        .map_err(|e| format!("surface caps: {e:?}"))?;

        let Some(extent) = clamp_swapchain_extent(
            caps.current_extent,
            caps.min_image_extent,
            caps.max_image_extent,
            req_w,
            req_h,
        ) else {
            destroy_swapchain_only(inner);
            return Ok(());
        };

        let formats = unsafe {
            inner
                .surface_loader
                .get_physical_device_surface_formats(inner.physical_device, inner.surface)
        }
        .map_err(|e| format!("surface formats: {e:?}"))?;
        let chosen_fmt = formats
            .iter()
            .copied()
            .find(|f| f.format == vk::Format::R8G8B8A8_UNORM)
            .or_else(|| formats.first().copied())
            .ok_or_else(|| "No surface formats".to_string())?;

        let mut image_count = caps.min_image_count + 1;
        if caps.max_image_count > 0 && image_count > caps.max_image_count {
            image_count = caps.max_image_count;
        }

        if !caps.supported_usage_flags.contains(vk::ImageUsageFlags::TRANSFER_DST) {
            return Err("Vulkan surface does not support TRANSFER_DST usage".to_string());
        }
        let mut usage = vk::ImageUsageFlags::TRANSFER_DST;
        if caps.supported_usage_flags.contains(vk::ImageUsageFlags::COLOR_ATTACHMENT) {
            usage |= vk::ImageUsageFlags::COLOR_ATTACHMENT;
        }
        let composite_alpha = [
            vk::CompositeAlphaFlagsKHR::OPAQUE,
            vk::CompositeAlphaFlagsKHR::INHERIT,
            vk::CompositeAlphaFlagsKHR::PRE_MULTIPLIED,
            vk::CompositeAlphaFlagsKHR::POST_MULTIPLIED,
        ]
        .into_iter()
        .find(|flag| caps.supported_composite_alpha.contains(*flag))
        .ok_or_else(|| "No supported Vulkan swapchain composite alpha mode".to_string())?;

        let old_sc = inner.swapchain.take().map(|s| s.swapchain).unwrap_or(vk::SwapchainKHR::null());
        let sci = vk::SwapchainCreateInfoKHR::default()
            .surface(inner.surface)
            .min_image_count(image_count)
            .image_format(chosen_fmt.format)
            .image_color_space(chosen_fmt.color_space)
            .image_extent(extent)
            .image_array_layers(1)
            .image_usage(usage)
            .image_sharing_mode(vk::SharingMode::EXCLUSIVE)
            .pre_transform(caps.current_transform)
            .composite_alpha(composite_alpha)
            .present_mode(vk::PresentModeKHR::FIFO)
            .clipped(true)
            .old_swapchain(old_sc);

        let swapchain = match unsafe { inner.swapchain_loader.create_swapchain(&sci, None) } {
            Ok(sc) => sc,
            Err(e) => {
                if old_sc != vk::SwapchainKHR::null() {
                    unsafe { inner.swapchain_loader.destroy_swapchain(old_sc, None) };
                }
                return Err(format!("create_swapchain: {e:?}"));
            }
        };

        if old_sc != vk::SwapchainKHR::null() {
            unsafe { inner.swapchain_loader.destroy_swapchain(old_sc, None) };
        }

        let images = match unsafe { inner.swapchain_loader.get_swapchain_images(swapchain) } {
            Ok(imgs) => imgs,
            Err(e) => {
                unsafe { inner.swapchain_loader.destroy_swapchain(swapchain, None) };
                return Err(format!("get_swapchain_images: {e:?}"));
            }
        };

        inner.swapchain = Some(SwapchainState {
            swapchain,
            images,
            extent,
            _format: chosen_fmt.format,
        });
        Ok(())
    }

    fn ensure_staging_buffer(inner: &mut VulkanInner, required: u64) -> Result<(), String> {
        if let Some(st) = &inner.staging {
            if st.capacity >= required {
                return Ok(());
            }
        }
        if let Some(old) = inner.staging.take() {
            unsafe {
                let _ = inner.device.device_wait_idle();
                inner.device.destroy_buffer(old.buffer, None);
                inner.device.free_memory(old.memory, None);
            }
        }

        let bci = vk::BufferCreateInfo::default()
            .size(required)
            .usage(vk::BufferUsageFlags::TRANSFER_SRC)
            .sharing_mode(vk::SharingMode::EXCLUSIVE);
        let buffer = unsafe { inner.device.create_buffer(&bci, None) }
            .map_err(|e| format!("create_buffer: {e:?}"))?;
        let reqs = unsafe { inner.device.get_buffer_memory_requirements(buffer) };
        let mem_props = unsafe {
            inner
                .instance
                .get_physical_device_memory_properties(inner.physical_device)
        };
        let wanted = vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT;
        let Some(mem_type) = (0..mem_props.memory_type_count).find(|&i| {
            (reqs.memory_type_bits & (1 << i)) != 0
                && mem_props.memory_types[i as usize]
                    .property_flags
                    .contains(wanted)
        }) else {
            unsafe { inner.device.destroy_buffer(buffer, None) };
            return Err("No host-visible memory type".to_string());
        };
        let alloc = vk::MemoryAllocateInfo::default()
            .allocation_size(reqs.size)
            .memory_type_index(mem_type);
        let memory = match unsafe { inner.device.allocate_memory(&alloc, None) } {
            Ok(m) => m,
            Err(e) => {
                unsafe { inner.device.destroy_buffer(buffer, None) };
                return Err(format!("allocate_memory: {e:?}"));
            }
        };
        if let Err(e) = unsafe { inner.device.bind_buffer_memory(buffer, memory, 0) } {
            unsafe {
                inner.device.free_memory(memory, None);
                inner.device.destroy_buffer(buffer, None);
            }
            return Err(format!("bind_buffer_memory: {e:?}"));
        }

        inner.staging = Some(StagingBuffer {
            buffer,
            memory,
            capacity: required,
        });
        Ok(())
    }

    fn destroy_swapchain_only(inner: &mut VulkanInner) {
        if let Some(sc) = inner.swapchain.take() {
            unsafe { inner.swapchain_loader.destroy_swapchain(sc.swapchain, None) };
        }
    }

    fn teardown_inner(mut inner: VulkanInner) {
        unsafe {
            let _ = inner.device.device_wait_idle();
            destroy_swapchain_only(&mut inner);
            if let Some(st) = inner.staging.take() {
                inner.device.destroy_buffer(st.buffer, None);
                inner.device.free_memory(st.memory, None);
            }
            if let Some(p) = inner.compute_pipeline.take() {
                inner.device.destroy_pipeline(p, None);
            }
            if let Some(pl) = inner.compute_pipeline_layout.take() {
                inner.device.destroy_pipeline_layout(pl, None);
            }
            if let Some(dsl) = inner.compute_ds_layout.take() {
                inner.device.destroy_descriptor_set_layout(dsl, None);
            }
            if let Some(m) = inner.composite_shader.take() {
                inner.device.destroy_shader_module(m, None);
            }
            if let Some(m) = inner.transition_shader.take() {
                inner.device.destroy_shader_module(m, None);
            }
            inner.device.destroy_fence(inner.in_flight, None);
            inner.device.destroy_semaphore(inner.render_finished, None);
            inner.device.destroy_semaphore(inner.image_available, None);
            inner.device.destroy_command_pool(inner.cmd_pool, None);
            inner.device.destroy_device(None);
            inner.surface_loader.destroy_surface(inner.surface, None);
            inner.instance.destroy_instance(None);
            if !inner.window.is_null() {
                ANativeWindow_release(inner.window);
            }
        }
    }
}

#[cfg(target_os = "android")]
pub use android_vk::VulkanSurfaceSession;

#[cfg(not(target_os = "android"))]
pub struct VulkanSurfaceSession {
    epoch: Mutex<u64>,
}

#[cfg(not(target_os = "android"))]
impl VulkanSurfaceSession {
    pub fn new() -> Self {
        Self {
            epoch: Mutex::new(0),
        }
    }

    pub fn epoch(&self) -> u64 {
        self.epoch.lock().map(|g| *g).unwrap_or(0)
    }

    pub fn destroy_surface(&self) {
        if let Ok(mut g) = self.epoch.lock() {
            *g += 1;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn swapchain_extent_guards_zero_and_clamps_bounds() {
        let min = vk::Extent2D { width: 64, height: 64 };
        let max = vk::Extent2D { width: 4096, height: 4096 };
        let dyn_cur = vk::Extent2D { width: u32::MAX, height: u32::MAX };

        assert_eq!(clamp_swapchain_extent(dyn_cur, min, max, 0, 1080), None);
        assert_eq!(clamp_swapchain_extent(dyn_cur, min, max, 1080, 0), None);
        assert_eq!(
            clamp_swapchain_extent(dyn_cur, min, max, 8192, 16),
            Some(vk::Extent2D { width: 4096, height: 64 })
        );
    }

    #[test]
    fn validates_spirv_header() {
        assert!(validate_spirv_bytes(&[0, 1, 2]).is_err());
        let mut fake_spv = vec![0u8; 24];
        fake_spv[0..4].copy_from_slice(&0x0723_0203u32.to_le_bytes());
        assert_eq!(validate_spirv_bytes(&fake_spv).unwrap().len(), 6);
    }

    #[test]
    fn vulkan_probe_never_panics_on_headless_host() {
        let info = probe_vulkan_driver();
        // Either succeeds on a Vulkan host or cleanly reports unavailable without panicking
        assert!(info.available || info.error.is_some() || info.device_name.is_empty());
    }
}
