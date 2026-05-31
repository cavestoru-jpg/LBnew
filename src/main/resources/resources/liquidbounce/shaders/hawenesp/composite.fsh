/**
 * Hawen-style ESP final composite.
 *
 * `texture0` is the Kawase-blurred silhouette FB (filled colored entity boxes
 * blurred to a soft glow). The blur chain is a straight average of binary-alpha
 * input, so its rgb is silhouette-color * coverage and its a is coverage —
 * mathematically equivalent to a premultiplied-alpha blur.
 *
 * Output uses TRANSLUCENT_PREMULTIPLIED_ALPHA blend (`ONE, ONE_MINUS_SRC_ALPHA`):
 *   - Halo (outside silhouette, where blurred.a is partial): pure additive.
 *     Output is `vec4(rgb_contribution, 0.0)` so the blend equation degenerates
 *     to `dst = src + bg * (1 - 0) = src + bg`. When rgb is precision-zero (no
 *     light here), src adds zero, so the background is left untouched — no
 *     dark rim.
 *   - Chams (inside silhouette, where blurred.a is high): premultiplied alpha
 *     blend. Output is `vec4(rgb*a, a)` so the blend equation gives
 *     `dst = rgb*a + bg*(1-a)`, the standard alpha-over.
 */
#version 330 core

in vec2 texCoord;
out vec4 fragColor;

uniform sampler2D texture0;

layout(std140) uniform HawenCompositeData {
    // a == 0 → use sampled blurred color (already premultiplied) instead of this tint
    vec4 bloomTint;
    // a == 0 → use sampled mask color instead of this tint
    vec4 chamsTint;
    // x = bloomIntensity, y = chamsAlpha, z = chamsThreshold, w = bloomEnabled (>0.5)
    vec4 params;
};

void main() {
    vec4 blurred = texture(texture0, texCoord);

    float bloomIntensity = max(params.x, 0.0);
    float chamsAlpha     = clamp(params.y, 0.0, 1.0);
    float chamsThreshold = clamp(params.z, 0.0, 1.0);
    bool  bloomOn        = params.w > 0.5;

    // High-coverage texels (deep inside the entity silhouette) → chams overlay.
    if (chamsAlpha > 0.0 && blurred.a > chamsThreshold) {
        vec3 base = (chamsTint.a > 0.0) ? chamsTint.rgb : (blurred.rgb / max(blurred.a, 0.001));
        float a = chamsAlpha * ((chamsTint.a > 0.0) ? chamsTint.a : 1.0);
        if (a <= 0.0) discard;
        fragColor = vec4(base * a, a);
        return;
    }

    // Otherwise → additive halo contribution.
    if (!bloomOn || bloomIntensity <= 0.0) discard;

    vec3 contrib;
    if (bloomTint.a > 0.0) {
        contrib = bloomTint.rgb * blurred.a * bloomIntensity;
    } else {
        // blurred.rgb is silhouette-color * coverage already (premultiplied via averaging).
        contrib = blurred.rgb * bloomIntensity;
    }

    if (max(max(contrib.r, contrib.g), contrib.b) <= 0.001) discard;

    fragColor = vec4(contrib, 0.0);
}
