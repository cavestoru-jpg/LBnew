/**
 * NebulaChams fragment shader.
 *
 * Paints an animated, model-space procedural pattern onto entity models (body / armor / held items).
 * Several styles are available (Nebula volumetric fractal, smooth Blobs, Plasma, flowing Liquid),
 * mapped through a 3-stop lavender / periwinkle palette (or a user palette), with adjustable fill
 * opacity and a soft fresnel silhouette outline. Animation is driven by `Globals.GameTime`; speed,
 * scale, palette and outline come from the NebulaChamsData UBO.
 */
#version 330

/* #moj_import <minecraft:globals.glsl> */
layout(std140) uniform Globals {
    ivec3 CameraBlockPos;
    vec3 CameraOffset;
    vec2 ScreenSize;
    float GlintAlpha;
    float GameTime;
    int MenuBlurRadius;
    int UseRgss;
};

uniform sampler2D Sampler0; // source texture (skin / atlas) - used for the alpha cutout

layout(std140) uniform NebulaChamsData {
    vec4 nebulaParams;   // x=speed, y=scale, z=fillOpacity, w=outlineEnabled
    vec4 nebulaOutline;  // rgb=outline colour, w=outline width (fresnel power)
    vec4 nebulaParams2;  // x=style, y=customColours, z/w unused
    vec4 uColorDark;     // palette: void / background
    vec4 uColorMid;      // palette: mid
    vec4 uColorBright;   // palette: highlight
};

in vec3 v_modelPos;
in vec3 v_viewNormal;
in vec2 texCoord0;
in vec4 vertexColor;

out vec4 fragColor;

#define MODEL_FREQ 4.5
#define TIME_SCALE 1200.0

// ---- Nebula (volumetric fractal) ----
#define ITER 16
#define VOLSTEPS 20
#define TILE 0.85
#define BRIGHTNESS 0.0020
#define DARKMATTER 0.30
#define DISTFADING 0.72
#define STEPSIZE 0.10
#define DENSITY 520.0

// ---- Noise helpers (for Blobs / Liquid) ----
float hash13(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

float vnoise(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float n000 = hash13(i + vec3(0.0, 0.0, 0.0));
    float n100 = hash13(i + vec3(1.0, 0.0, 0.0));
    float n010 = hash13(i + vec3(0.0, 1.0, 0.0));
    float n110 = hash13(i + vec3(1.0, 1.0, 0.0));
    float n001 = hash13(i + vec3(0.0, 0.0, 1.0));
    float n101 = hash13(i + vec3(1.0, 0.0, 1.0));
    float n011 = hash13(i + vec3(0.0, 1.0, 1.0));
    float n111 = hash13(i + vec3(1.0, 1.0, 1.0));
    float nx00 = mix(n000, n100, f.x);
    float nx10 = mix(n010, n110, f.x);
    float nx01 = mix(n001, n101, f.x);
    float nx11 = mix(n011, n111, f.x);
    float nxy0 = mix(nx00, nx10, f.y);
    float nxy1 = mix(nx01, nx11, f.y);
    return mix(nxy0, nxy1, f.z);
}

float fbm(vec3 p) {
    float a = 0.5;
    float s = 0.0;
    for (int i = 0; i < 5; i++) {
        s += a * vnoise(p);
        p *= 2.02;
        a *= 0.5;
    }
    return s;
}

// Volumetric fractal nebula -> structural intensity in [0,1].
float patternNebula(vec3 mp, float time) {
    vec3 dir = normalize(vec3(mp.xy, 1.2));
    vec3 from = vec3(1.0, 0.5, 0.5) + mp + vec3(time * 0.20, time * 0.12, time * 0.05);

    vec3 col = vec3(0.0);
    float fade = 1.0;
    float s = 0.1;
    for (int r = 0; r < VOLSTEPS; r++) {
        vec3 p = from + dir * s * 0.5;
        p.x = abs(TILE - mod(p.x, TILE * 2.0));
        p.y = abs(TILE - mod(p.y, TILE * 2.0));
        p.z = abs(TILE - mod(p.z, TILE * 2.0));
        p.x += 0.02 * sin(time + p.z * 2.0);
        p.y += 0.02 * cos(time * 1.2 + p.x * 2.0);
        p.z += 0.02 * sin(time * 0.7 + p.y * 2.0);
        float a = 0.0;
        float pa = 0.0;
        for (int i = 0; i < ITER; i++) {
            float l2 = dot(p, p);
            p = abs(p) / l2 - 0.53;
            a += abs(length(p) - pa);
            pa = length(p);
        }
        float dm = max(0.0, DARKMATTER - a * a * 0.001);
        a = a * a * a;
        if (r > 6) fade *= 1.0 - dm;
        col += vec3(s, s * s, s * s * s * s) * a * BRIGHTNESS * fade;
        fade *= DISTFADING;
        s += STEPSIZE;
    }
    return 1.0 - exp(-length(col) * DENSITY);
}

// Smooth, rounded "lava-lamp" blobs.
float patternBlobs(vec3 mp, float time) {
    vec3 q = mp * 0.55;
    vec3 w = vec3(
        fbm(q + time * 0.10),
        fbm(q + vec3(5.2, 1.3, 2.1) + time * 0.12),
        fbm(q + vec3(1.7, 9.2, 3.4) - time * 0.08)
    );
    float n = fbm(q * 1.15 + 1.4 * w);
    return smoothstep(0.30, 0.72, n);
}

// Classic plasma.
float patternPlasma(vec3 mp, float time) {
    vec3 p = mp * 1.1;
    float pl = sin(p.x * 2.0 + time)
        + sin(p.y * 2.3 + time * 1.1)
        + sin(p.z * 1.7 + time * 0.8)
        + sin(length(p.xy) * 3.0 - time * 1.3);
    return 0.5 + 0.5 * sin(pl * 0.8);
}

// Flowing, heavily domain-warped liquid.
float patternLiquid(vec3 mp, float time) {
    vec3 q = mp * 0.7 + vec3(time * 0.15, time * 0.10, 0.0);
    vec3 w = vec3(
        fbm(q),
        fbm(q + vec3(3.1, 1.7, 8.2)),
        fbm(q + vec3(7.3, 2.9, 4.1))
    );
    float n = fbm(q + 2.2 * w);
    return smoothstep(0.25, 0.85, n);
}

void main() {
    // Alpha cutout against the source texture so the fill matches the real visible shape (skin
    // transparency, item silhouette). Unconditional so the sampler is always used.
    float srcAlpha = texture(Sampler0, texCoord0).a;
    if (srcAlpha < 0.1) {
        discard;
    }

    float time = GameTime * TIME_SCALE * max(nebulaParams.x, 0.0);
    vec3 mp = v_modelPos * (MODEL_FREQ * max(nebulaParams.y, 0.05));

    int style = int(nebulaParams2.x + 0.5);
    float v;
    if (style == 1) {
        v = patternBlobs(mp, time);
    } else if (style == 2) {
        v = patternPlasma(mp, time);
    } else if (style == 3) {
        v = patternLiquid(mp, time);
    } else {
        v = patternNebula(mp, time);
    }
    v = pow(clamp(v, 0.0, 1.0), 0.85);

    // Palette: built-in lavender/periwinkle, or the user's custom colours.
    vec3 cDark = vec3(0.07, 0.05, 0.14);
    vec3 cMid = vec3(0.32, 0.20, 0.66);
    vec3 cBright = vec3(0.86, 0.86, 1.00);
    if (nebulaParams2.y > 0.5) {
        cDark = uColorDark.rgb;
        cMid = uColorMid.rgb;
        cBright = uColorBright.rgb;
    }

    vec3 outc = mix(cDark, cMid, smoothstep(0.05, 0.45, v));
    outc = mix(outc, cBright, smoothstep(0.45, 0.92, v));

    float fillOpacity = clamp(nebulaParams.z, 0.0, 1.0);
    bool outlineOn = nebulaParams.w > 0.5;

    outc *= fillOpacity;
    float alpha = clamp(vertexColor.a, 0.0, 1.0) * fillOpacity;

    // Soft additive fresnel rim outline (glow on the silhouette).
    if (outlineOn) {
        vec3 vn = normalize(v_viewNormal);
        float rim = smoothstep(0.30, 1.0, 1.0 - abs(vn.z));
        rim = pow(rim, max(nebulaOutline.w * 0.35, 0.4));
        outc += nebulaOutline.rgb * rim * 1.3;
        alpha = max(alpha, rim * clamp(vertexColor.a, 0.0, 1.0));
    }

    fragColor = vec4(clamp(outc, 0.0, 1.0), clamp(alpha, 0.0, 1.0));
}
