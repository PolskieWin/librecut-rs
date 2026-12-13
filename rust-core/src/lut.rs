use serde::{Deserialize, Serialize};

/// Parsed 3D `.cube` Lookup Table with trilinear RGB interpolation and 2D atlas packing
/// for both Vulkan and OpenGL ES 3.0 shaders.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Lut3D {
    pub title: String,
    pub size: usize,
    pub domain_min: [f32; 3],
    pub domain_max: [f32; 3],
    /// Flattened RGB triplets of length `size * size * size * 3`, indexed `((b * size + g) * size + r) * 3`.
    pub data: Vec<f32>,
}

impl Lut3D {
    pub fn identity(size: usize) -> Self {
        let size = size.clamp(2, 65);
        let mut data = Vec::with_capacity(size * size * size * 3);
        let denom = (size - 1) as f32;
        for b in 0..size {
            for g in 0..size {
                for r in 0..size {
                    data.push(r as f32 / denom);
                    data.push(g as f32 / denom);
                    data.push(b as f32 / denom);
                }
            }
        }
        Self {
            title: "Identity".to_string(),
            size,
            domain_min: [0.0, 0.0, 0.0],
            domain_max: [1.0, 1.0, 1.0],
            data,
        }
    }

    pub fn parse_cube(text: &str) -> Result<Self, String> {
        let mut title = String::from("Untitled LUT");
        let mut size: Option<usize> = None;
        let mut domain_min = [0.0f32, 0.0, 0.0];
        let mut domain_max = [1.0f32, 1.0, 1.0];
        let mut data = Vec::new();

        for raw_line in text.lines() {
            let line = raw_line.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            if let Some(rest) = line.strip_prefix("TITLE") {
                title = rest.trim().trim_matches('"').to_string();
                continue;
            }
            if let Some(rest) = line.strip_prefix("LUT_3D_SIZE") {
                let parsed: usize = rest
                    .trim()
                    .parse()
                    .map_err(|_| format!("Invalid LUT_3D_SIZE: {line}"))?;
                if !(2..=65).contains(&parsed) {
                    return Err(format!("Unsupported LUT_3D_SIZE: {parsed}"));
                }
                size = Some(parsed);
                data.reserve(parsed * parsed * parsed * 3);
                continue;
            }
            if let Some(rest) = line.strip_prefix("DOMAIN_MIN") {
                domain_min = parse_vec3(rest)?;
                continue;
            }
            if let Some(rest) = line.strip_prefix("DOMAIN_MAX") {
                domain_max = parse_vec3(rest)?;
                continue;
            }
            if line.starts_with("LUT_1D_SIZE") {
                return Err("1D LUTs are not supported; expected LUT_3D_SIZE".to_string());
            }
            let rgb = parse_vec3(line)?;
            data.extend_from_slice(&rgb);
        }

        let size = size.ok_or_else(|| "Missing LUT_3D_SIZE header".to_string())?;
        let expected = size * size * size * 3;
        if data.len() != expected {
            return Err(format!(
                "LUT entry count mismatch: expected {} floats, got {}",
                expected,
                data.len()
            ));
        }

        Ok(Self {
            title,
            size,
            domain_min,
            domain_max,
            data,
        })
    }

    /// Trilinearly samples the 3D LUT for input RGB in `[0.0, 1.0]`.
    pub fn sample(&self, r: f32, g: f32, b: f32) -> [f32; 3] {
        let nr = normalize(r, self.domain_min[0], self.domain_max[0]);
        let ng = normalize(g, self.domain_min[1], self.domain_max[1]);
        let nb = normalize(b, self.domain_min[2], self.domain_max[2]);

        let max_idx = (self.size - 1) as f32;
        let fr = nr * max_idx;
        let fg = ng * max_idx;
        let fb = nb * max_idx;

        let r0 = fr.floor() as usize;
        let g0 = fg.floor() as usize;
        let b0 = fb.floor() as usize;
        let r1 = (r0 + 1).min(self.size - 1);
        let g1 = (g0 + 1).min(self.size - 1);
        let b1 = (b0 + 1).min(self.size - 1);

        let dr = fr - r0 as f32;
        let dg = fg - g0 as f32;
        let db = fb - b0 as f32;

        let c000 = self.at(r0, g0, b0);
        let c100 = self.at(r1, g0, b0);
        let c010 = self.at(r0, g1, b0);
        let c110 = self.at(r1, g1, b0);
        let c001 = self.at(r0, g0, b1);
        let c101 = self.at(r1, g0, b1);
        let c011 = self.at(r0, g1, b1);
        let c111 = self.at(r1, g1, b1);

        let c00 = lerp3(c000, c100, dr);
        let c10 = lerp3(c010, c110, dr);
        let c01 = lerp3(c001, c101, dr);
        let c11 = lerp3(c011, c111, dr);

        let c0 = lerp3(c00, c10, dg);
        let c1 = lerp3(c01, c11, dg);
        lerp3(c0, c1, db)
    }

    /// Packs the 3D LUT into a horizontal RGBA8 strip (`width = size * size`, `height = size`)
    /// so both OpenGL ES 3.0 and Vulkan shaders can sample it with standard 2D bilinear textures.
    pub fn pack_rgba8_strip(&self) -> (u32, u32, Vec<u8>) {
        let w = self.size * self.size;
        let h = self.size;
        let mut out = vec![0u8; w * h * 4];
        for g in 0..self.size {
            for b in 0..self.size {
                for r in 0..self.size {
                    let c = self.at(r, g, b);
                    let x = b * self.size + r;
                    let idx = (g * w + x) * 4;
                    out[idx] = (c[0].clamp(0.0, 1.0) * 255.0).round() as u8;
                    out[idx + 1] = (c[1].clamp(0.0, 1.0) * 255.0).round() as u8;
                    out[idx + 2] = (c[2].clamp(0.0, 1.0) * 255.0).round() as u8;
                    out[idx + 3] = 255;
                }
            }
        }
        (w as u32, h as u32, out)
    }

    #[inline]
    fn at(&self, r: usize, g: usize, b: usize) -> [f32; 3] {
        let idx = ((b * self.size + g) * self.size + r) * 3;
        [self.data[idx], self.data[idx + 1], self.data[idx + 2]]
    }
}

fn normalize(v: f32, lo: f32, hi: f32) -> f32 {
    let span = (hi - lo).max(1e-6);
    ((v - lo) / span).clamp(0.0, 1.0)
}

fn lerp3(a: [f32; 3], b: [f32; 3], t: f32) -> [f32; 3] {
    [
        a[0] + (b[0] - a[0]) * t,
        a[1] + (b[1] - a[1]) * t,
        a[2] + (b[2] - a[2]) * t,
    ]
}

fn parse_vec3(s: &str) -> Result<[f32; 3], String> {
    let parts: Vec<&str> = s.split_whitespace().collect();
    if parts.len() < 3 {
        return Err(format!("Expected 3 floats, got: {s}"));
    }
    let a: f32 = parts[0].parse().map_err(|_| format!("Bad float: {}", parts[0]))?;
    let b: f32 = parts[1].parse().map_err(|_| format!("Bad float: {}", parts[1]))?;
    let c: f32 = parts[2].parse().map_err(|_| format!("Bad float: {}", parts[2]))?;
    Ok([a, b, c])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_cube_and_trilinear_interpolates() {
        let cube = r#"
# Demo 2x2x2 cube LUT
TITLE "Warm Invert Test"
LUT_3D_SIZE 2
DOMAIN_MIN 0.0 0.0 0.0
DOMAIN_MAX 1.0 1.0 1.0
0.0 0.0 0.0
1.0 0.0 0.0
0.0 1.0 0.0
1.0 1.0 0.0
0.0 0.0 1.0
1.0 0.0 1.0
0.0 1.0 1.0
1.0 1.0 1.0
"#;
        let lut = Lut3D::parse_cube(cube).unwrap();
        assert_eq!(lut.title, "Warm Invert Test");
        assert_eq!(lut.size, 2);
        let mid = lut.sample(0.5, 0.25, 0.75);
        assert!((mid[0] - 0.5).abs() < 1e-5);
        assert!((mid[1] - 0.25).abs() < 1e-5);
        assert!((mid[2] - 0.75).abs() < 1e-5);

        let (w, h, strip) = lut.pack_rgba8_strip();
        assert_eq!((w, h), (4, 2));
        assert_eq!(strip.len(), 32);
    }
}
