/**
 * HandChams fragment shader (first-person held item).
 *
 * Two styles selected via HandChamsData.x:
 *   0 = Waves  - flowing, smoky lavender waves.
 *   1 = Cosmos - dark space with drifting stars that periodically link into constellations and break
 *                apart again, plus twinkling.
 *
 * Driven in the item's texture-UV space (sticks to the item surface) and animated from Globals.GameTime.
 * Reuses the NebulaChams vertex shader (provides texCoord0 / vertexColor).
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

uniform sampler2D Sampler0; // item texture - used for the alpha cutout (keeps the item shape)

layout(std140) uniform HandChamsData {
    vec4 handParams;  // x=speed, y=scale, z=mode, w=fillOpacity
    vec4 handColorA;  // primary (waves lines / constellation lines)
    vec4 handColorB;  // accent (wave highlight / stars)
    vec4 handColorBg; // background
};

in vec3 v_modelPos;
in vec3 v_viewNormal;
in vec2 texCoord0;
in vec4 vertexColor;

out vec4 fragColor;

#define TIME_SCALE 1200.0

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i + vec2(0.0, 0.0));
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float fbm(vec2 p) {
    float a = 0.5;
    float s = 0.0;
    for (int i = 0; i < 5; i++) {
        s += a * vnoise(p);
        p = p * 2.03 + 7.1;
        a *= 0.5;
    }
    return s;
}

// Distance from point p to segment a-b.
float segDist(vec2 p, vec2 a, vec2 b) {
    vec2 pa = p - a;
    vec2 ba = b - a;
    float h = clamp(dot(pa, ba) / max(dot(ba, ba), 1e-5), 0.0, 1.0);
    return length(pa - ba * h);
}

vec3 waves(vec2 uv, float t, vec3 cBg, vec3 cA, vec3 cB) {
    vec2 warp = vec2(
        fbm(uv * 0.5 + vec2(0.0, t * 0.6)),
        fbm(uv * 0.5 + vec2(5.2, 1.3) - t * 0.4)
    );
    float n = fbm(uv * 0.6 + 2.2 * warp);
    float flow = 0.5 + 0.5 * sin(n * 6.2831 * 1.6 + uv.y * 0.25);
    flow = pow(flow, 1.3);

    vec3 col = mix(cBg, cA, smoothstep(0.15, 0.85, flow));
    col = mix(col, cB, smoothstep(0.78, 1.0, flow));
    return col;
}

// One layer of small, crisp, gently twinkling background stars.
float starLayer(vec2 uv, float t, float density) {
    vec2 g = uv * density;
    vec2 id = floor(g);
    vec2 f = fract(g) - 0.5;
    float h = hash21(id);
    if (h < 0.55) return 0.0; // only some cells hold a star
    vec2 sp = 0.7 * (vec2(hash21(id + 11.3), hash21(id + 27.7)) - 0.5);
    float d = length(f - sp);
    float size = mix(0.018, 0.045, hash21(id + 5.1));
    // Crisp dot + a faint halo.
    float dot = smoothstep(size, 0.0, d) + 0.25 * smoothstep(size * 3.0, 0.0, d);
    float tw = 0.7 + 0.3 * sin(t * 2.0 + h * 40.0); // gentle, never fully off
    return dot * tw;
}

// A single comet: glowing head with a finite, tapering, sparkling tail along a gently arcing path.
float comet(vec2 uv, float t, float seed) {
    float period = 6.0;
    float lp = mod(t * 0.6 + seed * 3.37, period);
    float prog = lp / 2.0; // crosses during the first 2s of each period
    if (prog > 1.0) return 0.0;
    float fade = smoothstep(0.0, 0.15, prog) * smoothstep(1.0, 0.6, prog);

    // Direction and off-screen start, randomised per comet.
    float a = -0.5 + hash21(vec2(seed, 3.1)) * 1.0;
    vec2 dir = normalize(vec2(0.9, a));
    vec2 perpDir = vec2(-dir.y, dir.x);
    vec2 start = vec2(-0.35, 0.3 + hash21(vec2(seed)) * 0.8);

    float travel = 2.7;
    float arc = (hash21(vec2(seed, 9.0)) - 0.5) * 0.9; // gentle curved path
    vec2 head = start + dir * (prog * travel) + perpDir * arc * sin(prog * 3.14159);

    // Tangent of the arc (so the tail follows the curve).
    vec2 tangent = normalize(dir + perpDir * arc * 3.14159 * cos(prog * 3.14159) / travel);

    vec2 rel = uv - head;
    float along = dot(rel, -tangent); // distance behind the head
    float perp = dot(rel, vec2(-tangent.y, tangent.x));

    float L = 0.32; // FINITE tail length
    float inTail = step(0.0, along) * step(along, L);
    float taper = clamp(1.0 - along / L, 0.0, 1.0); // 1 at head -> 0 at tail tip
    float width = 0.020 * taper * taper; // narrows to a point
    float spark = 0.65 + 0.35 * sin(along * 55.0 + t * 9.0 + seed * 12.0); // lively sparkle
    float tail = smoothstep(width, 0.0, abs(perp)) * pow(taper, 1.4) * spark * inTail;

    float hd = length(rel);
    float headGlow = smoothstep(0.022, 0.0, hd) + 0.5 * smoothstep(0.06, 0.0, hd);

    return (tail * 0.9 + headGlow) * fade;
}

vec3 cosmos(vec2 baseUv, float t, vec3 cBg, vec3 cA, vec3 cB) {
    vec3 col = cBg;

    // Dense, crisp, gently twinkling star field (two layers).
    float field = starLayer(baseUv, t, 9.0) * 0.85 + starLayer(baseUv + 3.7, t * 1.2, 16.0) * 0.55;
    col += cB * field;

    // Constellation: crisp stars connected by smoothly pulsing lines.
    vec2 uv = baseUv * 3.0;
    vec2 gv = fract(uv) - 0.5;
    vec2 id = floor(uv);

    vec2 stars[9];
    float seeds[9];
    int idx = 0;
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 offs = vec2(float(x), float(y));
            float h = hash21(id + offs);
            seeds[idx] = h;
            // Gentle drift (smaller + slower) so the constellation stays "precise".
            stars[idx] = offs + 0.26 * vec2(sin(t * 0.6 + h * 6.2831), cos(t * 0.7 + h * 6.2831));
            idx++;
        }
    }

    float glow = 0.0;
    for (int i = 0; i < 9; i++) {
        float d = length(gv - stars[i]);
        float tw = 0.75 + 0.25 * sin(t * 2.5 + seeds[i] * 30.0);
        // Crisp core + small halo.
        glow += (smoothstep(0.035, 0.0, d) + 0.30 * smoothstep(0.09, 0.0, d)) * tw;
    }

    float lines = 0.0;
    vec2 c = stars[4];
    for (int i = 0; i < 9; i++) {
        if (i == 4) continue;
        // Slow, smooth connection pulse (fades in/out instead of snapping).
        float conn = smoothstep(0.25, 0.85, 0.5 + 0.5 * sin(t * 0.45 + (seeds[i] + seeds[4]) * 14.0));
        float near = smoothstep(1.5, 0.9, length(c - stars[i])); // soft length cutoff
        float ld = segDist(gv, c, stars[i]);
        lines += smoothstep(0.013, 0.0, ld) * conn * near;
    }

    col += cA * clamp(lines, 0.0, 1.0) * 0.9;
    col += cB * clamp(glow, 0.0, 1.0);

    // Comets sweep across SCREEN space (so they reliably cross the item regardless of its UVs).
    vec2 suv = gl_FragCoord.xy / max(ScreenSize, vec2(1.0));
    suv.x *= ScreenSize.x / max(ScreenSize.y, 1.0);
    float comets = 0.0;
    for (int i = 0; i < 4; i++) {
        comets += comet(suv, t, float(i) * 1.91);
    }
    col += cB * clamp(comets, 0.0, 1.0);

    return col;
}

void main() {
    float srcAlpha = texture(Sampler0, texCoord0).a;
    if (srcAlpha < 0.1) {
        discard;
    }

    float time = GameTime * TIME_SCALE * max(handParams.x, 0.0);
    float scale = max(handParams.y, 0.05);
    int mode = int(handParams.z + 0.5);
    bool custom = handColorBg.w > 0.5;

    vec3 col;
    if (mode == 1) {
        // Cosmos defaults: deep space, pink/red stars + lines.
        vec3 cBg = custom ? handColorBg.rgb : vec3(0.04, 0.04, 0.07);
        vec3 cA  = custom ? handColorA.rgb  : vec3(0.85, 0.20, 0.32);
        vec3 cB  = custom ? handColorB.rgb  : vec3(1.00, 0.36, 0.50);
        col = cosmos(texCoord0 * (10.0 * scale), time * 0.3, cBg, cA, cB);
    } else {
        // Waves defaults: soft lavender / periwinkle smoke.
        vec3 cBg = custom ? handColorBg.rgb : vec3(0.86, 0.87, 0.96);
        vec3 cA  = custom ? handColorA.rgb  : vec3(0.53, 0.56, 0.84);
        vec3 cB  = custom ? handColorB.rgb  : vec3(0.93, 0.94, 1.00);
        col = waves(texCoord0 * (40.0 * scale), time, cBg, cA, cB);
    }

    float alpha = clamp(vertexColor.a, 0.0, 1.0) * clamp(handParams.w, 0.0, 1.0);
    fragColor = vec4(clamp(col, 0.0, 1.0), alpha);
}
