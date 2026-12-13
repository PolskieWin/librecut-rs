use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum GraphicsBackend {
    Vulkan,
    OpenGlEs,
    CpuFallback,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum BackendPreference {
    #[default]
    Auto,
    ForceVulkan,
    ForceOpenGlEs,
    ForceCpu,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum VulkanDeviceKind {
    DiscreteGpu,
    IntegratedGpu,
    VirtualGpu,
    Cpu,
    #[default]
    Other,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct VulkanProbeInfo {
    pub available: bool,
    pub api_major: u32,
    pub api_minor: u32,
    pub api_patch: u32,
    pub driver_version: u32,
    pub vendor_id: u32,
    pub device_id: u32,
    pub device_name: String,
    pub device_kind: VulkanDeviceKind,
    pub has_graphics_queue: bool,
    pub has_compute_queue: bool,
    pub has_swapchain_ext: bool,
    pub has_android_surface_ext: bool,
    pub max_image_dimension_2d: u32,
    pub is_software_renderer: bool,
    pub error: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct GlesProbeInfo {
    pub available: bool,
    pub major_version: u32,
    pub minor_version: u32,
    pub vendor: String,
    pub renderer: String,
    pub version_string: String,
    pub max_texture_size: u32,
    pub has_compute_shaders: bool,
    pub has_external_oes: bool,
    pub is_software_renderer: bool,
    pub error: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct GpuSelectionResult {
    pub selected_backend: GraphicsBackend,
    pub fallback_chain: Vec<GraphicsBackend>,
    pub vulkan_score: i32,
    pub gles_score: i32,
    pub vulkan_usable: bool,
    pub gles_usable: bool,
    pub decision_reason: String,
    pub driver_warnings: Vec<String>,
    pub preference_used: BackendPreference,
    pub vulkan: VulkanProbeInfo,
    pub gles: GlesProbeInfo,
}

pub fn is_software_name(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    lower.contains("swiftshader")
        || lower.contains("llvmpipe")
        || lower.contains("lavapipe")
        || lower.contains("software")
        || lower.contains("android emulator")
        || lower.contains("google swiftshader")
}

/// Evaluates real probed Vulkan 1.1+ and OpenGL ES 3.0+ driver reports against mobile GPU
/// stability heuristics and picks the fastest reliable backend + ordered fallback chain.
pub fn select_best_backend(
    vulkan: &VulkanProbeInfo,
    gles: &GlesProbeInfo,
    preference: BackendPreference,
) -> GpuSelectionResult {
    let mut warnings = Vec::new();

    let vulkan_usable = vulkan.available
        && (vulkan.api_major > 1 || (vulkan.api_major == 1 && vulkan.api_minor >= 1))
        && vulkan.has_graphics_queue
        && vulkan.has_swapchain_ext
        && vulkan.max_image_dimension_2d >= 2048;

    let gles_usable = gles.available
        && gles.major_version >= 3
        && gles.max_texture_size >= 2048;

    let vk_score = score_vulkan(vulkan, vulkan_usable, &mut warnings);
    let gl_score = score_gles(gles, gles_usable, &mut warnings);

    let mut chain = Vec::with_capacity(3);
    let reason: String;

    match preference {
        BackendPreference::ForceCpu => {
            chain.push(GraphicsBackend::CpuFallback);
            reason = "Manual override: CPU software renderer selected".to_string();
        }
        BackendPreference::ForceVulkan => {
            if vulkan_usable {
                chain.push(GraphicsBackend::Vulkan);
            } else {
                warnings.push("Vulkan override requested but driver is unusable; falling back".to_string());
            }
            if gles_usable {
                chain.push(GraphicsBackend::OpenGlEs);
            }
            chain.push(GraphicsBackend::CpuFallback);
            reason = if vulkan_usable {
                format!("Manual override: Vulkan {}.{} ({})", vulkan.api_major, vulkan.api_minor, vulkan.device_name)
            } else {
                "Vulkan override unavailable; fell back to next working backend".to_string()
            };
        }
        BackendPreference::ForceOpenGlEs => {
            if gles_usable {
                chain.push(GraphicsBackend::OpenGlEs);
            } else {
                warnings.push("OpenGL ES override requested but driver is unusable; falling back".to_string());
            }
            if vulkan_usable {
                chain.push(GraphicsBackend::Vulkan);
            }
            chain.push(GraphicsBackend::CpuFallback);
            reason = if gles_usable {
                format!("Manual override: OpenGL ES {}.{} ({})", gles.major_version, gles.minor_version, gles.renderer)
            } else {
                "OpenGL ES override unavailable; fell back to next working backend".to_string()
            };
        }
        BackendPreference::Auto => {
            if vulkan_usable && gles_usable {
                if vk_score >= gl_score {
                    chain.push(GraphicsBackend::Vulkan);
                    chain.push(GraphicsBackend::OpenGlEs);
                    chain.push(GraphicsBackend::CpuFallback);
                    reason = format!(
                        "Auto-selected Vulkan {}.{} on {} (score {} vs GLES {})",
                        vulkan.api_major, vulkan.api_minor, vulkan.device_name, vk_score, gl_score
                    );
                } else {
                    chain.push(GraphicsBackend::OpenGlEs);
                    chain.push(GraphicsBackend::Vulkan);
                    chain.push(GraphicsBackend::CpuFallback);
                    reason = format!(
                        "Auto-selected OpenGL ES {}.{} on {} (score {} vs Vulkan {})",
                        gles.major_version, gles.minor_version, gles.renderer, gl_score, vk_score
                    );
                }
            } else if vulkan_usable {
                chain.push(GraphicsBackend::Vulkan);
                chain.push(GraphicsBackend::CpuFallback);
                reason = format!(
                    "Auto-selected Vulkan {}.{} on {} (OpenGL ES unavailable)",
                    vulkan.api_major, vulkan.api_minor, vulkan.device_name
                );
            } else if gles_usable {
                chain.push(GraphicsBackend::OpenGlEs);
                chain.push(GraphicsBackend::CpuFallback);
                reason = format!(
                    "Auto-selected OpenGL ES {}.{} on {} (Vulkan unavailable or below 1.1)",
                    gles.major_version, gles.minor_version, gles.renderer
                );
            } else {
                chain.push(GraphicsBackend::CpuFallback);
                reason = "No usable GPU driver detected; using deterministic CPU fallback".to_string();
            }
        }
    }

    let selected_backend = chain[0];
    GpuSelectionResult {
        selected_backend,
        fallback_chain: chain,
        vulkan_score: vk_score,
        gles_score: gl_score,
        vulkan_usable,
        gles_usable,
        decision_reason: reason,
        driver_warnings: warnings,
        preference_used: preference,
        vulkan: vulkan.clone(),
        gles: gles.clone(),
    }
}

fn score_vulkan(vk: &VulkanProbeInfo, usable: bool, warnings: &mut Vec<String>) -> i32 {
    if !usable {
        return -100;
    }
    let mut score = 0i32;

    // Hardware vs CPU/SwiftShader
    let sw = vk.is_software_renderer
        || vk.device_kind == VulkanDeviceKind::Cpu
        || is_software_name(&vk.device_name);
    if sw {
        score -= 45;
        warnings.push(format!("Vulkan driver '{}' is software-emulated", vk.device_name));
    } else {
        score += match vk.device_kind {
            VulkanDeviceKind::DiscreteGpu => 50,
            VulkanDeviceKind::IntegratedGpu => 46,
            VulkanDeviceKind::VirtualGpu => 20,
            _ => 30,
        };
    }

    // API version tier
    if vk.api_major > 1 || vk.api_minor >= 3 {
        score += 22;
    } else if vk.api_minor == 2 {
        score += 18;
    } else {
        score += 14;
    }

    // Capabilities
    if vk.has_compute_queue {
        score += 10;
    }
    if vk.has_android_surface_ext {
        score += 5;
    }
    if vk.max_image_dimension_2d >= 8192 {
        score += 6;
    } else if vk.max_image_dimension_2d >= 4096 {
        score += 4;
    }

    // Real-world Android GPU driver quirk adjustments
    let name = vk.device_name.to_ascii_lowercase();
    if name.contains("adreno") {
        if let Some(series) = extract_first_number_after(&name, "adreno") {
            if series >= 600 {
                score += 14; // Adreno 6xx/7xx/8xx: mature fast Vulkan
            } else {
                score -= 22; // Adreno 5xx: older Vulkan drivers exhibit swapchain/shader bugs
                warnings.push(format!("Adreno {series} Vulkan driver penalized in favor of GLES3 stability"));
            }
        }
    } else if name.contains("mali") || name.contains("immortalis") {
        if name.contains("immortalis")
            || name.contains("mali-g7")
            || name.contains("mali-g6")
            || name.contains("mali-g57")
            || name.contains("mali-g52")
            || name.contains("mali-g68")
            || name.contains("mali-g78")
            || name.contains("mali-g710")
            || name.contains("mali-g715")
            || name.contains("mali-g720")
        {
            score += 12; // Valhall / modern Bifrost Vulkan
        } else if name.contains("mali-t") || name.contains("mali-g31") || name.contains("mali-g51") {
            score -= 20;
            warnings.push(format!("Legacy {} Vulkan driver penalized in favor of GLES3", vk.device_name));
        } else {
            score += 4;
        }
    } else if name.contains("xclipse") {
        score += 16; // Samsung Xclipse RDNA2/3
    } else if name.contains("powervr") || name.contains("rogue") || name.contains("img ") || name.contains("b-series") {
        score -= 26;
        warnings.push(format!("PowerVR/IMG '{}' Vulkan driver penalized; GLES3 preferred", vk.device_name));
    }

    score
}

fn score_gles(gl: &GlesProbeInfo, usable: bool, warnings: &mut Vec<String>) -> i32 {
    if !usable {
        return -100;
    }
    let mut score = 0i32;

    let sw = gl.is_software_renderer || is_software_name(&gl.renderer);
    if sw {
        score -= 40;
        warnings.push(format!("OpenGL ES renderer '{}' is software-emulated", gl.renderer));
    } else {
        score += 44;
    }

    // GLES 3.2 / 3.1 / 3.0 tier
    if gl.major_version > 3 || gl.minor_version >= 2 {
        score += 18;
    } else if gl.minor_version == 1 {
        score += 15;
    } else {
        score += 11;
    }

    if gl.has_compute_shaders {
        score += 5;
    }
    if gl.has_external_oes {
        score += 5;
    }
    if gl.max_texture_size >= 8192 {
        score += 5;
    } else if gl.max_texture_size >= 4096 {
        score += 3;
    }

    // Bonus on mobile GPUs where GLES3 driver is battle-tested vs weak Vulkan
    let name = gl.renderer.to_ascii_lowercase();
    if name.contains("powervr") || name.contains("rogue") || name.contains("mali-t") || name.contains("mali-g31") {
        score += 12;
    } else if name.contains("adreno") {
        if let Some(series) = extract_first_number_after(&name, "adreno") {
            if series < 600 {
                score += 12;
            }
        }
    }

    score
}

fn extract_first_number_after(haystack: &str, keyword: &str) -> Option<u32> {
    let idx = haystack.find(keyword)?;
    let tail = &haystack[idx + keyword.len()..];
    let mut digits = String::new();
    for ch in tail.chars() {
        if ch.is_ascii_digit() {
            digits.push(ch);
        } else if !digits.is_empty() {
            break;
        }
    }
    digits.parse().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hw_gles(renderer: &str) -> GlesProbeInfo {
        GlesProbeInfo {
            available: true,
            major_version: 3,
            minor_version: 2,
            vendor: "Qualcomm".into(),
            renderer: renderer.into(),
            version_string: "OpenGL ES 3.2".into(),
            max_texture_size: 8192,
            has_compute_shaders: true,
            has_external_oes: true,
            is_software_renderer: false,
            error: None,
        }
    }

    fn hw_vulkan(name: &str, minor: u32) -> VulkanProbeInfo {
        VulkanProbeInfo {
            available: true,
            api_major: 1,
            api_minor: minor,
            api_patch: 0,
            driver_version: 1,
            vendor_id: 0x5143,
            device_id: 1,
            device_name: name.into(),
            device_kind: VulkanDeviceKind::IntegratedGpu,
            has_graphics_queue: true,
            has_compute_queue: true,
            has_swapchain_ext: true,
            has_android_surface_ext: true,
            max_image_dimension_2d: 8192,
            is_software_renderer: false,
            error: None,
        }
    }

    #[test]
    fn picks_vulkan_on_modern_adreno_7xx_and_mali_g7xx() {
        let res = select_best_backend(
            &hw_vulkan("Adreno (TM) 740", 3),
            &hw_gles("Adreno (TM) 740"),
            BackendPreference::Auto,
        );
        assert_eq!(res.selected_backend, GraphicsBackend::Vulkan);
        assert_eq!(res.fallback_chain, vec![GraphicsBackend::Vulkan, GraphicsBackend::OpenGlEs, GraphicsBackend::CpuFallback]);

        let mali = select_best_backend(
            &hw_vulkan("Mali-G715-Immortalis MC11", 3),
            &hw_gles("Mali-G715-Immortalis MC11"),
            BackendPreference::Auto,
        );
        assert_eq!(mali.selected_backend, GraphicsBackend::Vulkan);
    }

    #[test]
    fn picks_gles_on_powervr_rogue_and_old_adreno_5xx() {
        let pvr = select_best_backend(
            &hw_vulkan("PowerVR Rogue GE8320", 1),
            &hw_gles("PowerVR Rogue GE8320"),
            BackendPreference::Auto,
        );
        assert_eq!(pvr.selected_backend, GraphicsBackend::OpenGlEs);
        assert_eq!(pvr.fallback_chain[0], GraphicsBackend::OpenGlEs);

        let adreno5 = select_best_backend(
            &hw_vulkan("Adreno (TM) 506", 1),
            &hw_gles("Adreno (TM) 506"),
            BackendPreference::Auto,
        );
        assert_eq!(adreno5.selected_backend, GraphicsBackend::OpenGlEs);
    }

    #[test]
    fn picks_hw_gles_over_swiftshader_vulkan() {
        let mut sw_vk = hw_vulkan("SwiftShader Device (LLVM 10.0.0)", 2);
        sw_vk.device_kind = VulkanDeviceKind::Cpu;
        sw_vk.is_software_renderer = true;
        let res = select_best_backend(&sw_vk, &hw_gles("Mali-G57"), BackendPreference::Auto);
        assert_eq!(res.selected_backend, GraphicsBackend::OpenGlEs);
    }

    #[test]
    fn falls_back_to_cpu_when_both_unavailable() {
        let res = select_best_backend(
            &VulkanProbeInfo::default(),
            &GlesProbeInfo::default(),
            BackendPreference::Auto,
        );
        assert_eq!(res.selected_backend, GraphicsBackend::CpuFallback);
        assert_eq!(res.fallback_chain, vec![GraphicsBackend::CpuFallback]);
    }
}
