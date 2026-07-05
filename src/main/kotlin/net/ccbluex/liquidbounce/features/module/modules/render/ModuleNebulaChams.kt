/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
package net.ccbluex.liquidbounce.features.module.modules.render

import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.pipeline.BlendFunction
import com.mojang.blaze3d.pipeline.ColorTargetState
import com.mojang.blaze3d.pipeline.DepthStencilState
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.platform.CompareOp
import com.mojang.blaze3d.shaders.UniformType
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.ClientShaders
import net.ccbluex.liquidbounce.render.ClientUniformDefine
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.render.writeStd140
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderSetup.OutlineProperty
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.resources.Identifier
import net.minecraft.util.Util
import java.util.function.BiFunction
import java.util.function.Function

/**
 * NebulaChams module.
 *
 * Paints a procedural, animated galactic-nebula effect directly onto target entity models. Unlike a
 * screen-space "shader chams", the nebula is computed in MODEL space (see `nebula.vsh`/`nebula.fsh`)
 * so the swirling pattern sticks to the body and follows it as it moves and rotates. The pattern is
 * animated from the vanilla `Globals.GameTime` uniform.
 *
 * Implementation mirrors [ModuleChams]: it substitutes the entity's [RenderType] via
 * [net.ccbluex.liquidbounce.injection.mixins.minecraft.render.entity.MixinLivingEntityRenderer], using
 * pipelines with a heavily-biased depth-stencil state so the chams render through walls (see-through),
 * while overriding both the vertex and fragment shaders of the standard entity snippet.
 */
@Suppress("TooManyFunctions")
object ModuleNebulaChams : ClientModule("NebulaChams", ModuleCategories.RENDER) {

    /**
     * Which model parts the nebula is painted onto. Body is the entity model itself, Armor is the worn
     * equipment (both reuse the same ENTITY-format pipeline via render-type substitution).
     */
    val targetBody by boolean("Body", true)
    val targetArmor by boolean("Armor", true)

    /**
     * Held items. NOTE: gated to entities' hands (THIRD_PERSON) only - GUI/inventory icons, dropped
     * items, item frames and the first-person hand are excluded. Off by default.
     */
    val targetItems by boolean("Items", false)

    /** Pattern style. */
    @Suppress("unused")
    enum class NebulaStyle(override val tag: String, val id: Int) : Tagged {
        NEBULA("Nebula", 0),
        BLOBS("Blobs", 1),
        PLASMA("Plasma", 2),
        LIQUID("Liquid", 3),
    }

    private val style by enumChoice("Style", NebulaStyle.NEBULA)

    /** Animation speed multiplier (pushed to the shader via the [ClientUniformDefine.NEBULA_CHAMS] UBO). */
    private val speed by float("Speed", 1.0F, 0.0F..5.0F)

    /** Pattern scale multiplier - larger values shrink the swirls (more detail across the body). */
    private val scale by float("Scale", 1.0F, 0.25F..4.0F)

    /** Opacity of the fill. 1 = solid, ~0.4 = glass, 0 = outline-only (with Outline on). */
    private val fillOpacity by float("FillOpacity", 1.0F, 0.0F..1.0F)

    /** Use the custom palette below instead of the built-in lavender/periwinkle one. */
    private val customColors by boolean("CustomColors", false)
    private val colorDark by color("ColorDark", Color4b(0x12, 0x0E, 0x24, 255))
    private val colorMid by color("ColorMid", Color4b(0x52, 0x33, 0xB0, 255))
    private val colorBright by color("ColorBright", Color4b(0xDC, 0xDD, 0xFA, 255))

    /** Glowing silhouette outline (fresnel rim) for edge definition. */
    private val outline by boolean("Outline", true)
    private val outlineColor by color("OutlineColor", Color4b(0xD8, 0xDD, 0xF4, 255))

    /** Outline thickness - higher = thinner, crisper rim. */
    private val outlineWidth by float("OutlineWidth", 3.0F, 1.0F..8.0F)

    /**
     * Per-effect UBO carrying [speed]/[scale] to the shaders. The entity batch renderer does not let
     * us bind a custom uniform per draw, so it is bound globally in
     * [net.ccbluex.liquidbounce.injection.mixins.blaze3d.MixinRenderSystem] (which hooks
     * `RenderSystem.bindDefaultUniforms`).
     *
     * IMPORTANT: the GPU buffer must only be written when NO render pass is active (mapping a buffer
     * mid-pass crashes). Therefore [updateNebulaUbo] (the write) is called from `flipFrame` (between
     * frames), while the bind during `bindDefaultUniforms` only reads the already-written [nebulaUboSlice].
     */
    private var uboBuffer: GpuBufferSlice? = null

    /**
     * Writes the current [speed]/[scale]/outline params into the UBO. MUST be called outside of any
     * render pass (it is invoked from `flipFrame`). Creates the buffer lazily on first call. Written
     * unconditionally every frame so live setting changes always take effect.
     */
    @JvmStatic
    fun updateNebulaUbo() {
        val slice = uboBuffer ?: ClientUniformDefine.NEBULA_CHAMS.createSingleBuffer().also { uboBuffer = it }
        val oc = outlineColor
        val cd = colorDark
        val cm = colorMid
        val cb = colorBright
        slice.writeStd140 {
            putVec4(speed, scale, fillOpacity, if (outline) 1.0F else 0.0F)
            putVec4(oc.r / 255.0F, oc.g / 255.0F, oc.b / 255.0F, outlineWidth)
            putVec4(style.id.toFloat(), if (customColors) 1.0F else 0.0F, 0.0F, 0.0F)
            putVec4(cd.r / 255.0F, cd.g / 255.0F, cd.b / 255.0F, 0.0F)
            putVec4(cm.r / 255.0F, cm.g / 255.0F, cm.b / 255.0F, 0.0F)
            putVec4(cb.r / 255.0F, cb.g / 255.0F, cb.b / 255.0F, 0.0F)
        }
    }

    /** The already-written UBO slice (or null before the first [updateNebulaUbo]). Safe to bind mid-pass. */
    @JvmStatic
    fun nebulaUboSlice(): GpuBufferSlice? = uboBuffer

    /**
     * When ON, the body's nebula does NOT write depth, so the entity's real armor (drawn afterwards,
     * Armor toggle OFF) occludes the body parts it covers - while the large depth bias still lets it
     * render THROUGH walls. When OFF (default) the body shows through the armor too.
     */
    val occludeBehindArmor by boolean("OccludeBehindArmor", false)

    /**
     * See-through: a large negative depth bias forces the fragments in front of occluding geometry.
     * @see ModuleChams
     */
    private val depthSeeThrough = DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true, 1F, -10000000F)

    /** Same see-through bias but WITHOUT depth write, so later-drawn armor can occlude the body. */
    private val depthOcclude = DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false, 1F, -10000000F)

    private fun RenderPipeline.Builder.forNebula(depth: DepthStencilState, overlaySampler: Boolean) {
        // ENTITY_SNIPPET (core/entity base, ENTITY format, Sampler0/Sampler2) + GLOBALS_SNIPPET (GameTime),
        // then override both shaders. Items bind no overlay sampler so omit Sampler1 for them.
        withSnippet(RenderPipelines.ENTITY_SNIPPET)
        withSnippet(RenderPipelines.GLOBALS_SNIPPET)
        withVertexShader(ClientShaders.Vertex.NebulaChams)
        withFragmentShader(ClientShaders.Fragment.NebulaChams)
        withUniform(ClientUniformDefine.NEBULA_CHAMS.uboName, UniformType.UNIFORM_BUFFER)
        if (overlaySampler) withSampler("Sampler1")
        withDepthStencilState(depth)
    }

    private fun translucentPipeline(name: String, depth: DepthStencilState) =
        ClientRenderPipelines.newPipeline(name) {
            forNebula(depth, overlaySampler = true)
            withColorTargetState(ColorTargetState(BlendFunction.TRANSLUCENT))
            withCull(false)
        }

    private fun cutoutPipeline(name: String, depth: DepthStencilState, cull: Boolean) =
        ClientRenderPipelines.newPipeline(name) {
            forNebula(depth, overlaySampler = true)
            if (!cull) withCull(false)
        }

    private val PIPELINE_TRANSLUCENT = translucentPipeline("nebula_chams/entity_translucent", depthSeeThrough)
    private val PIPELINE_TRANSLUCENT_OCC = translucentPipeline("nebula_chams/entity_translucent_occ", depthOcclude)
    private val PIPELINE_CUTOUT = cutoutPipeline("nebula_chams/entity_cutout", depthSeeThrough, cull = true)
    private val PIPELINE_CUTOUT_OCC = cutoutPipeline("nebula_chams/entity_cutout_occ", depthOcclude, cull = true)
    private val PIPELINE_CUTOUT_NC = cutoutPipeline(
        "nebula_chams/entity_cutout_no_cull",
        depthSeeThrough,
        cull = false
    )
    private val PIPELINE_CUTOUT_NC_OCC = cutoutPipeline(
        "nebula_chams/entity_cutout_no_cull_occ",
        depthOcclude,
        cull = false
    )

    private val PIPELINE_ITEM: RenderPipeline =
        ClientRenderPipelines.newPipeline("nebula_chams/item") {
            forNebula(depthSeeThrough, overlaySampler = false)
            withColorTargetState(ColorTargetState(BlendFunction.TRANSLUCENT))
            withCull(false)
        }

    private fun translucentType(pipeline: RenderPipeline, texture: Identifier, affectsOutline: Boolean) =
        RenderType.create(
            "nebula_entity_translucent",
            RenderSetup.builder(pipeline)
                .withTexture("Sampler0", texture)
                .useLightmap().useOverlay().affectsCrumbling().sortOnUpload()
                .setOutline(if (affectsOutline) OutlineProperty.AFFECTS_OUTLINE else OutlineProperty.NONE)
                .createRenderSetup()
        )

    private fun cutoutType(
        pipeline: RenderPipeline,
        name: String,
        texture: Identifier,
        affectsOutline: Boolean
    ) = RenderType.create(
        name,
        RenderSetup.builder(pipeline)
            .withTexture("Sampler0", texture)
            .useLightmap().useOverlay().affectsCrumbling()
            .setOutline(
                if (affectsOutline) OutlineProperty.AFFECTS_OUTLINE else OutlineProperty.NONE
            )
            .createRenderSetup()
    )

    // See-through (default) + occlude variants. Body chooses based on [occludeBehindArmor]; armor and
    // the no-cull entity case always use the see-through variant.
    private val TRANSLUCENT = Util.memoize<Identifier, Boolean, RenderType> { t, o ->
        translucentType(PIPELINE_TRANSLUCENT, t, o)
    }
    private val TRANSLUCENT_OCC = Util.memoize<Identifier, Boolean, RenderType> { t, o ->
        translucentType(PIPELINE_TRANSLUCENT_OCC, t, o)
    }
    private val CUTOUT = Util.memoize<Identifier, RenderType> { t ->
        cutoutType(PIPELINE_CUTOUT, "nebula_entity_cutout", t, true)
    }
    private val CUTOUT_OCC = Util.memoize<Identifier, RenderType> { t ->
        cutoutType(PIPELINE_CUTOUT_OCC, "nebula_entity_cutout", t, true)
    }
    private val CUTOUT_NC = Util.memoize<Identifier, Boolean, RenderType> { t, o ->
        cutoutType(PIPELINE_CUTOUT_NC, "nebula_entity_cutout_no_cull", t, o)
    }
    private val CUTOUT_NC_OCC = Util.memoize<Identifier, Boolean, RenderType> { t, o ->
        cutoutType(PIPELINE_CUTOUT_NC_OCC, "nebula_entity_cutout_no_cull", t, o)
    }

    private val ITEM_TYPE = Util.memoize<Identifier, RenderType> { t ->
        RenderType.create(
            "nebula_item",
            RenderSetup.builder(PIPELINE_ITEM).withTexture("Sampler0", t).useLightmap().createRenderSetup()
        )
    }

    /** Body render type (occlude-aware). */
    @JvmStatic
    fun bodyTranslucent(texture: Identifier, affectsOutline: Boolean): RenderType =
        (if (occludeBehindArmor) TRANSLUCENT_OCC else TRANSLUCENT).apply(texture, affectsOutline)

    @JvmStatic
    fun bodyCutout(texture: Identifier): RenderType =
        (if (occludeBehindArmor) CUTOUT_OCC else CUTOUT).apply(texture)

    @JvmStatic
    fun bodyCutoutNoCull(texture: Identifier, affectsOutline: Boolean): RenderType =
        (if (occludeBehindArmor) CUTOUT_NC_OCC else CUTOUT_NC).apply(texture, affectsOutline)

    /** Armor render type (always see-through, no-cull entity pipeline). */
    @JvmStatic
    fun armor(texture: Identifier): RenderType = CUTOUT_NC.apply(texture, false)

    /** Held-item render type, keyed by the item's atlas texture. */
    @JvmStatic
    fun item(texture: Identifier): RenderType = ITEM_TYPE.apply(texture)

}
