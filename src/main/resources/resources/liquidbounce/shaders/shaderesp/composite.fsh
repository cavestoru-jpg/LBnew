/**
 * ShaderEsp final composite.
 *
 * Takes both the Kawase-blurred silhouette (texture0, soft glow) and the original
 * SHARP silhouette (texture1, a == coverage inside the model). This lets the glow be
 * masked to the model (inner glow, no spill), draw a crisp model-shaped chams fill,
 * and an outline ring along the silhouette edge.
 *
 * Blend = TRANSLUCENT_PREMULTIPLIED_ALPHA (ONE, ONE_MINUS_SRC_ALPHA):
 *   - additive contributions output vec4(rgb, 0)        → dst = src + bg
 *   - alpha-over contributions output vec4(rgb*a, a)    → dst = rgb*a + bg*(1-a)
 */
#version 330 core

in vec2 texCoord;
out vec4 fragColor;

uniform sampler2D texture0; // blurred glow
uniform sampler2D texture1; // sharp silhouette

layout(std140) uniform ShaderEspData {
    vec4 outlineColor;  // rgb + a (a > 0 enables outline)
    // x = bloomIntensity, y = chamsAlpha, z = glowMode (0 outer, 1 inner, 2 both), w = outlineEnabled
    vec4 params;
    // x = edgeThreshold (higher = thinner line), y = lineGlow, z = chamsThreshold, w = unused
    vec4 params2;
};

void main() {
    vec4 blurred = texture(texture0, texCoord);
    vec4 sharp = texture(texture1, texCoord);

    float intensity = max(params.x, 0.0);
    float chamsAlpha = clamp(params.y, 0.0, 1.0);
    int glowMode = int(params.z + 0.5);
    bool outlineOn = params.w > 0.5;
    float edgeThreshold = clamp(params2.x, 0.0, 0.999);
    float lineGlow = max(params2.y, 0.0);
    float chamsThreshold = clamp(params2.z, 0.0, 1.0);

    // Linearly-filtered coverage: ~0.5 exactly on the silhouette boundary.
    float cov = sharp.a;
    bool inside = cov > 0.5;

    // OUTLINE: a thin crisp line right on the model edge (where cov crosses 0.5),
    // plus an optional faint glow added along it. No fuzzy halo.
    if (outlineOn && outlineColor.a > 0.0) {
        float edge = 1.0 - abs(cov - 0.5) * 2.0; // peaks at the boundary
        if (edge > edgeThreshold) {
            float t = (edge - edgeThreshold) / max(1.0 - edgeThreshold, 0.001);
            float a = clamp(outlineColor.a * t, 0.0, 1.0);
            // crisp line (alpha-over) with a small additive glow folded in
            vec3 rgb = outlineColor.rgb * (1.0 + blurred.a * lineGlow);
            fragColor = vec4(rgb * a, a);
            return;
        }
    }

    // CHAMS: crisp fill inside the model (alpha-over).
    if (chamsAlpha > 0.0 && cov > chamsThreshold) {
        vec3 base = sharp.rgb / max(cov, 0.001);
        fragColor = vec4(base * chamsAlpha, chamsAlpha);
        return;
    }

    // GLOW (additive). glowMode masks where it is allowed to appear.
    bool emit = (glowMode == 2) || (glowMode == 0 && !inside) || (glowMode == 1 && inside);
    if (!emit || intensity <= 0.0) {
        discard;
    }

    vec3 contrib = blurred.rgb * intensity;
    if (max(max(contrib.r, contrib.g), contrib.b) <= 0.001) {
        discard;
    }
    fragColor = vec4(contrib, 0.0);
}
