/**
 * NebulaChams vertex shader.
 *
 * Reuses the vanilla `core/entity` machinery (DefaultVertexFormat.ENTITY, ProjMat * ModelViewMat),
 * but additionally exposes the raw MODEL-SPACE vertex position as a varying so the fragment shader
 * can compute a procedural nebula that is locked to the entity body (it rotates and moves with the
 * model, instead of living in screen space).
 *
 * The vanilla entity vertex shader does NOT pass `Position` to the fragment stage, which is why we
 * author our own. UBO blocks are inlined (no live #moj_import) to match the rest of LiquidBounce's
 * custom shaders.
 */
#version 330

/* #moj_import <minecraft:dynamictransforms.glsl> */
layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
    mat4 TextureMat;
};
/* #moj_import <minecraft:projection.glsl> */
layout(std140) uniform Projection {
    mat4 ProjMat;
};

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in vec3 Normal;

out vec3 v_modelPos;
out vec3 v_viewNormal;
out vec2 texCoord0;
out vec4 vertexColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    // Model/entity-local position - stable on the body, rotates with the model parts.
    v_modelPos = Position;
    // View-space normal for the fresnel silhouette outline.
    v_viewNormal = mat3(ModelViewMat) * Normal;
    texCoord0 = UV0;
    vertexColor = Color * ColorModulator;
}
