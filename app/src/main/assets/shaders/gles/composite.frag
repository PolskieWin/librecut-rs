#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uSourceTex;
uniform sampler2D uBaseTex;
uniform sampler2D uLutTex;
uniform sampler2D uMatteTex;

uniform vec4 uCanvasAndSrc;   // dstW, dstH, srcW, srcH
uniform vec4 uTransform0;     // tx, ty, scaleX, scaleY
uniform vec4 uTransform1;     // rotRad, opacity, flipH, flipV
uniform vec4 uCropRect;       // left, top, right, bottom
uniform vec4 uColor0;         // brightness, contrast, saturation, exposure
uniform vec4 uColor1;         // highlights, shadows, temperature, tint
uniform vec4 uColor2;         // sharpen, vignette, fade, grain
uniform vec4 uLutParams;      // lutEnabled, lutSize, lutIntensity, hdrMode
uniform vec4 uEffectParams;   // effectId, intensity, speed, timeSec
uniform vec4 uChroma0;        // enabled, keyR, keyG, keyB
uniform vec4 uChroma1;        // similarity, smoothness, spill, blendMode
uniform vec4 uMask0;          // maskId, cx, cy, width
uniform vec4 uMask1;          // height, rotRad, feather, invert
uniform vec4 uMatteParams;    // aiCutoutEnabled, feather, hasMatte, passIndex

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

vec3 hlgToSdr(vec3 v) {
    vec3 lin = mix(v * v / 3.0, (exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12.0, step(0.5, v));
    vec3 mapped = lin / (1.0 + lin * 0.55);
    return pow(clamp(mapped, 0.0, 1.0), vec3(1.0 / 2.2));
}

vec3 pqToSdr(vec3 v) {
    float m1 = 0.1593017578125;
    float m2 = 78.84375;
    float c1 = 0.8359375;
    float c2 = 18.8515625;
    float c3 = 18.6875;
    vec3 vp = pow(max(v, vec3(0.0)), vec3(1.0 / m2));
    vec3 lin = pow(max(vp - c1, vec3(0.0)) / max(c2 - c3 * vp, vec3(1e-5)), vec3(1.0 / m1)) * 10.0;
    vec3 mapped = (lin * (2.51 * lin + 0.03)) / (lin * (2.43 * lin + 0.59) + 0.14);
    return pow(clamp(mapped, 0.0, 1.0), vec3(1.0 / 2.2));
}

vec3 sampleLut3D(vec3 rgb, float size) {
    float maxIdx = size - 1.0;
    float bCoord = clamp(rgb.b, 0.0, 1.0) * maxIdx;
    float b0 = floor(bCoord);
    float b1 = min(b0 + 1.0, maxIdx);
    float fracB = bCoord - b0;

    float invW = 1.0 / (size * size);
    float invH = 1.0 / size;
    float rOff = clamp(rgb.r, 0.0, 1.0) * maxIdx;
    float gOff = clamp(rgb.g, 0.0, 1.0) * maxIdx;

    vec2 uv0 = vec2((b0 * size + rOff + 0.5) * invW, (gOff + 0.5) * invH);
    vec2 uv1 = vec2((b1 * size + rOff + 0.5) * invW, (gOff + 0.5) * invH);
    return mix(texture(uLutTex, uv0).rgb, texture(uLutTex, uv1).rgb, fracB);
}

vec3 applyColorGrade(vec3 c, vec2 uv) {
    if (uLutParams.w > 0.5 && uLutParams.w < 1.5) {
        c = hlgToSdr(c);
    } else if (uLutParams.w >= 1.5) {
        c = pqToSdr(c);
    }
    c *= exp2(uColor0.w);
    c += vec3(uColor0.x);
    c = (c - 0.5) * (1.0 + uColor0.y) + 0.5;

    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float hiMask = smoothstep(0.5, 1.0, luma);
    float shMask = 1.0 - smoothstep(0.0, 0.5, luma);
    c += vec3(uColor1.x * hiMask * 0.35 + uColor1.y * shMask * 0.35);

    c.r += uColor1.z * 0.14;
    c.b -= uColor1.z * 0.14;
    c.g += uColor1.w * 0.10;

    luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    c = mix(vec3(luma), c, 1.0 + uColor0.z);

    if (uColor2.z > 0.001) {
        c = mix(c, vec3(0.08) + c * 0.85, uColor2.z);
    }
    if (uLutParams.x > 0.5 && uLutParams.y >= 2.0) {
        vec3 graded = sampleLut3D(clamp(c, 0.0, 1.0), uLutParams.y);
        c = mix(c, graded, clamp(uLutParams.z, 0.0, 1.0));
    }
    if (uColor2.y > 0.001) {
        float dist = distance(uv, vec2(0.5));
        float vig = smoothstep(0.35, 0.92, dist);
        c *= 1.0 - vig * uColor2.y * 0.85;
    }
    if (uColor2.w > 0.001) {
        float n = (hash21(uv * 512.0 + uEffectParams.w * 13.0) - 0.5) * uColor2.w * 0.25;
        c += vec3(n);
    }
    return clamp(c, 0.0, 1.0);
}

float evalMask(vec2 uv) {
    int mid = int(uMask0.x + 0.5);
    if (mid == 0) return 1.0;
    vec2 d = uv - uMask0.yz;
    float cs = cos(-uMask1.y);
    float sn = sin(-uMask1.y);
    vec2 p = vec2(d.x * cs - d.y * sn, d.x * sn + d.y * cs);
    float feather = max(uMask1.z, 0.002);
    float m = 1.0;
    if (mid == 1) {
        m = smoothstep(-feather, feather, p.y);
    } else if (mid == 2) {
        vec2 r = max(vec2(uMask0.w, uMask1.x) * 0.5, vec2(0.01));
        float dist = length(p / r);
        m = 1.0 - smoothstep(1.0 - feather, 1.0 + feather, dist);
    } else if (mid == 3) {
        vec2 halfSize = max(vec2(uMask0.w, uMask1.x) * 0.5, vec2(0.01));
        vec2 q = abs(p) - halfSize;
        float dist = max(q.x, q.y);
        m = 1.0 - smoothstep(-feather, feather, dist);
    } else if (mid == 4) {
        float band = max(uMask1.x * 0.5, 0.01);
        m = 1.0 - smoothstep(band - feather, band + feather, abs(p.y));
    }
    return uMask1.w > 0.5 ? (1.0 - m) : m;
}

vec3 blendColor(vec3 base, vec3 top, int mode) {
    if (mode == 1) return 1.0 - (1.0 - base) * (1.0 - top);
    if (mode == 2) return base * top;
    if (mode == 3) return mix(2.0 * base * top, 1.0 - 2.0 * (1.0 - base) * (1.0 - top), step(0.5, base));
    if (mode == 4) return min(base + top, vec3(1.0));
    if (mode == 5) return min(base, top);
    if (mode == 6) return max(base, top);
    return top;
}

void main() {
    vec4 dst = texture(uBaseTex, vec2(vUv.x, 1.0 - vUv.y));
    vec2 centered = vUv - 0.5 - uTransform0.xy;

    int fx = int(uEffectParams.x + 0.5);
    float fxAmt = clamp(uEffectParams.y, 0.0, 1.0);
    float t = uEffectParams.w * max(uEffectParams.z, 0.1);

    if (fx == 5) {
        centered += vec2(sin(t * 37.0), cos(t * 43.0)) * 0.025 * fxAmt;
    } else if (fx == 6) {
        float pulse = 1.0 + 0.18 * fxAmt * (0.5 + 0.5 * sin(t * 8.0));
        centered /= pulse;
    }

    float cs = cos(-uTransform1.x);
    float sn = sin(-uTransform1.x);
    vec2 rot = vec2(centered.x * cs - centered.y * sn, centered.x * sn + centered.y * cs);
    vec2 scaled = rot / max(uTransform0.zw, vec2(0.01));
    vec2 srcUv = scaled + 0.5;

    if (uTransform1.z > 0.5) srcUv.x = 1.0 - srcUv.x;
    if (uTransform1.w > 0.5) srcUv.y = 1.0 - srcUv.y;

    if (srcUv.x < uCropRect.x || srcUv.x > uCropRect.z ||
        srcUv.y < uCropRect.y || srcUv.y > uCropRect.w ||
        srcUv.x < 0.0 || srcUv.x > 1.0 || srcUv.y < 0.0 || srcUv.y > 1.0) {
        fragColor = dst;
        return;
    }

    vec2 texel = 1.0 / max(uCanvasAndSrc.zw, vec2(1.0));
    vec4 samp = texture(uSourceTex, srcUv);

    if (uColor2.x > 0.001) {
        vec3 n = texture(uSourceTex, srcUv + vec2(0.0, -texel.y)).rgb
               + texture(uSourceTex, srcUv + vec2(0.0,  texel.y)).rgb
               + texture(uSourceTex, srcUv + vec2(-texel.x, 0.0)).rgb
               + texture(uSourceTex, srcUv + vec2( texel.x, 0.0)).rgb;
        samp.rgb = clamp(samp.rgb + (samp.rgb * 4.0 - n) * uColor2.x * 0.35, 0.0, 1.0);
    }

    if (fx == 1) {
        float band = floor(srcUv.y * 24.0 + floor(t * 14.0));
        float shift = (hash21(vec2(band, floor(t * 12.0))) - 0.5) * 0.08 * fxAmt;
        samp.r = texture(uSourceTex, srcUv + vec2(shift, 0.0)).r;
        samp.b = texture(uSourceTex, srcUv - vec2(shift, 0.0)).b;
    } else if (fx == 2) {
        vec2 off = vec2(0.015 * fxAmt, 0.004 * fxAmt);
        samp.r = texture(uSourceTex, srcUv + off).r;
        samp.b = texture(uSourceTex, srcUv - off).b;
    } else if (fx == 3) {
        float r = 1.0 + fxAmt * 6.0;
        vec3 acc = samp.rgb * 0.2;
        acc += texture(uSourceTex, srcUv + vec2( r,  0.0) * texel).rgb * 0.1;
        acc += texture(uSourceTex, srcUv + vec2(-r,  0.0) * texel).rgb * 0.1;
        acc += texture(uSourceTex, srcUv + vec2( 0.0,  r) * texel).rgb * 0.1;
        acc += texture(uSourceTex, srcUv + vec2( 0.0, -r) * texel).rgb * 0.1;
        acc += texture(uSourceTex, srcUv + vec2( r,  r) * texel).rgb * 0.1;
        acc += texture(uSourceTex, srcUv + vec2(-r,  r) * texel).rgb * 0.1;
        acc += texture(uSourceTex, srcUv + vec2( r, -r) * texel).rgb * 0.1;
        acc += texture(uSourceTex, srcUv + vec2(-r, -r) * texel).rgb * 0.1;
        samp.rgb = acc;
    } else if (fx == 4) {
        float scan = sin(srcUv.y * 420.0 + t * 18.0) * 0.06 * fxAmt;
        float ca = 0.006 * fxAmt;
        samp.r = texture(uSourceTex, srcUv + vec2(ca, 0.0)).r;
        samp.b = texture(uSourceTex, srcUv - vec2(ca, 0.0)).b;
        samp.rgb = clamp(samp.rgb - vec3(scan), 0.0, 1.0);
    } else if (fx == 7) {
        float g = dot(samp.rgb, vec3(0.299, 0.587, 0.114));
        samp.rgb = mix(samp.rgb, vec3(g), fxAmt);
    } else if (fx == 8) {
        vec3 sep = vec3(
            dot(samp.rgb, vec3(0.393, 0.769, 0.189)),
            dot(samp.rgb, vec3(0.349, 0.686, 0.168)),
            dot(samp.rgb, vec3(0.272, 0.534, 0.131))
        );
        samp.rgb = mix(samp.rgb, clamp(sep, 0.0, 1.0), fxAmt);
    } else if (fx == 9) {
        vec3 gx = texture(uSourceTex, srcUv + vec2(texel.x, 0.0)).rgb - texture(uSourceTex, srcUv - vec2(texel.x, 0.0)).rgb;
        vec3 gy = texture(uSourceTex, srcUv + vec2(0.0, texel.y)).rgb - texture(uSourceTex, srcUv - vec2(0.0, texel.y)).rgb;
        vec3 edge = sqrt(gx * gx + gy * gy) * 3.0;
        samp.rgb = clamp(samp.rgb + edge * fxAmt, 0.0, 1.0);
    }

    vec3 rgb = applyColorGrade(samp.rgb, srcUv);
    float alpha = samp.a * clamp(uTransform1.y, 0.0, 1.0);

    if (uChroma0.x > 0.5) {
        vec3 keyCol = uChroma0.yzw;
        float dist = distance(rgb, keyCol);
        float sim = max(uChroma1.x, 0.01);
        float sm = max(uChroma1.y, 0.01);
        alpha *= smoothstep(sim, sim + sm, dist);
        if (uChroma1.z > 0.001) {
            float luma = dot(rgb, vec3(0.299, 0.587, 0.114));
            float spillFactor = (1.0 - smoothstep(sim, sim + sm * 2.5, dist)) * uChroma1.z;
            rgb = mix(rgb, vec3(luma), spillFactor);
        }
    }

    alpha *= evalMask(srcUv);

    if (uMatteParams.x > 0.5 && uMatteParams.z > 0.5) {
        float matte = texture(uMatteTex, srcUv).r;
        float feather = clamp(uMatteParams.y, 0.001, 0.49);
        alpha *= smoothstep(0.5 - feather, 0.5 + feather, matte);
    }

    vec3 blended = blendColor(dst.rgb, rgb, int(uChroma1.w + 0.5));
    vec3 outRgb = mix(dst.rgb, blended, clamp(alpha, 0.0, 1.0));
    float outA = clamp(dst.a + alpha * (1.0 - dst.a), 0.0, 1.0);
    fragColor = vec4(outRgb, outA);
}
