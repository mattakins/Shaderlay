#version 450

layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 outColor;

layout(push_constant) uniform RenderParams {
    vec2 resolution;
    float opacity;
    float time;
    int effect;
    int premultiplyAlpha;
} params;

vec4 overlayColor(vec3 color, float alpha) {
    vec3 outputColor = params.premultiplyAlpha != 0 ? color * alpha : color;
    return vec4(outputColor, alpha);
}

void main() {
    vec2 pixel = v_Uv * params.resolution;
    float opacity = clamp(params.opacity, 0.0, 1.0);

    // None
    if (params.effect == 0) {
        outColor = vec4(0.0);
        return;
    }

    // CRT monitor
    if (params.effect == 1) {
        vec2 centered = v_Uv - 0.5;
        float vignette = smoothstep(0.85, 0.15, length(centered));
        float line = 0.82 + 0.18 * sin(pixel.y * 3.14159265);
        float pulse = 0.96 + 0.04 * sin(params.time * 2.0);
        float alpha = opacity * (0.12 + (1.0 - vignette) * 0.20);
        vec3 phosphor = vec3(0.15, 0.75, 0.28) * line * pulse;
        outColor = overlayColor(phosphor, alpha);
        return;
    }

    // Scanlines: a multi-pixel period avoids sampling every fragment at the
    // same sine phase, which would alias into a uniform tint.
    if (params.effect == 2) {
        float phase = fract(pixel.y / 6.0);
        float band = 1.0 - smoothstep(0.20, 0.55, phase);
        outColor = overlayColor(vec3(0.0), band * opacity * 0.55);
        return;
    }

    // LCD grid
    if (params.effect == 3) {
        vec2 cell = fract(pixel / 8.0);
        float vertical = 1.0 - smoothstep(0.0, 0.22, cell.x);
        float horizontal = 1.0 - smoothstep(0.0, 0.22, cell.y);
        float grid = max(vertical, horizontal);
        outColor = overlayColor(vec3(0.0), (0.03 + grid * 0.38) * opacity);
        return;
    }

    // Unknown effects remain transparent; the service routes external shaders
    // through the OpenGL ES backend.
    outColor = vec4(0.0);
}
