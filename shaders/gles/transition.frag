#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uFromTex;
uniform sampler2D uToTex;
uniform int uTransitionId;
uniform float uProgress;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec2 uv = vUv;
    float p = clamp(uProgress, 0.0, 1.0);
    vec4 col = vec4(0.0, 0.0, 0.0, 1.0);
    int id = uTransitionId;

    if (id == 0) {
        col = mix(texture(uFromTex, uv), texture(uToTex, uv), p);
    } else if (id == 1) {
        col = (p < 0.5) ? texture(uFromTex, uv) * (1.0 - p * 2.0) : texture(uToTex, uv) * ((p - 0.5) * 2.0);
        col.a = 1.0;
    } else if (id == 2) {
        col = (p < 0.5) ? mix(texture(uFromTex, uv), vec4(1.0), p * 2.0) : mix(vec4(1.0), texture(uToTex, uv), (p - 0.5) * 2.0);
    } else if (id == 3) {
        vec2 aUv = uv + vec2(p, 0.0);
        vec2 bUv = uv - vec2(1.0 - p, 0.0);
        col = (aUv.x <= 1.0) ? texture(uFromTex, aUv) : texture(uToTex, bUv);
    } else if (id == 4) {
        vec2 aUv = uv - vec2(p, 0.0);
        vec2 bUv = uv + vec2(1.0 - p, 0.0);
        col = (aUv.x >= 0.0) ? texture(uFromTex, aUv) : texture(uToTex, bUv);
    } else if (id == 5) {
        vec2 aUv = uv + vec2(0.0, p);
        vec2 bUv = uv - vec2(0.0, 1.0 - p);
        col = (aUv.y <= 1.0) ? texture(uFromTex, aUv) : texture(uToTex, bUv);
    } else if (id == 6) {
        vec2 aUv = uv - vec2(0.0, p);
        vec2 bUv = uv + vec2(0.0, 1.0 - p);
        col = (aUv.y >= 0.0) ? texture(uFromTex, aUv) : texture(uToTex, bUv);
    } else if (id == 7) {
        vec2 aUv = (uv - 0.5) / (1.0 + p * 0.85) + 0.5;
        vec2 bUv = (uv - 0.5) * (1.85 - p * 0.85) + 0.5;
        col = mix(texture(uFromTex, clamp(aUv, 0.0, 1.0)), texture(uToTex, clamp(bUv, 0.0, 1.0)), smoothstep(0.2, 0.8, p));
    } else if (id == 8) {
        vec2 aUv = (uv - 0.5) * (1.0 + p * 0.85) + 0.5;
        vec2 bUv = (uv - 0.5) / (1.85 - p * 0.85) + 0.5;
        col = mix(texture(uFromTex, clamp(aUv, 0.0, 1.0)), texture(uToTex, clamp(bUv, 0.0, 1.0)), smoothstep(0.2, 0.8, p));
    } else if (id == 9) {
        float blur = sin(p * 3.14159265) * 0.035;
        vec4 a = (texture(uFromTex, uv + vec2(p, 0.0)) + texture(uFromTex, uv + vec2(p + blur, 0.0)) + texture(uFromTex, uv + vec2(p - blur, 0.0))) / 3.0;
        vec4 b = (texture(uToTex, uv - vec2(1.0 - p, 0.0)) + texture(uToTex, uv - vec2(1.0 - p + blur, 0.0)) + texture(uToTex, uv - vec2(1.0 - p - blur, 0.0))) / 3.0;
        col = (uv.x + p <= 1.0) ? a : b;
    } else if (id == 10) {
        float band = floor(uv.y * 18.0);
        float jitter = (hash12(vec2(band, floor(p * 20.0))) - 0.5) * 0.14 * sin(p * 3.14159265);
        vec2 jUv = clamp(uv + vec2(jitter, 0.0), 0.0, 1.0);
        col = (p < 0.5) ? texture(uFromTex, jUv) : texture(uToTex, jUv);
    } else if (id == 11) {
        float edge = smoothstep(p - 0.03, p + 0.03, uv.x);
        col = mix(texture(uToTex, uv), texture(uFromTex, uv), edge);
    } else {
        float angle = sin(p * 3.14159265) * 3.14159265;
        float cs = cos(angle);
        float sn = sin(angle);
        vec2 d = uv - 0.5;
        vec2 rUv = clamp(vec2(d.x * cs - d.y * sn, d.x * sn + d.y * cs) + 0.5, 0.0, 1.0);
        col = mix(texture(uFromTex, rUv), texture(uToTex, rUv), p);
    }

    fragColor = col;
}
