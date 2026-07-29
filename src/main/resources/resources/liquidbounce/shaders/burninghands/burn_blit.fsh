#version 150

uniform sampler2D MaskSampler;

in vec2 uv;
out vec4 outColor;

/*
 * 1:1 blit of the hand-mask capture back onto the main framebuffer.
 * The mask holds the vanilla-rasterized hands on a transparent background;
 * alpha-blending reproduces them exactly where the mask has coverage.
 */
void main() {
    vec4 color = texture(MaskSampler, uv);
    if (color.a < 0.003) discard;
    outColor = vec4(color.rgb, color.a);
}
