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
import com.mojang.blaze3d.pipeline.RenderPipeline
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
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.resources.Identifier
import net.minecraft.util.Util
import java.util.function.Function

/**
 * HandChams - applies an animated procedural shader to the FIRST-PERSON held item.
 *
 * Hooked from [net.ccbluex.liquidbounce.injection.mixins.minecraft.render.feature.MixinItemFeatureRenderer]
 * for the FIRST_PERSON hand display contexts. Reuses the NebulaChams vertex shader and the global UBO
 * binding mechanism in [net.ccbluex.liquidbounce.injection.mixins.blaze3d.MixinRenderSystem].
 */
object ModuleHandChams : ClientModule("HandChams", ModuleCategories.RENDER) {

    @Suppress("unused")
    enum class HandStyle(override val tag: String, val id: Int) : Tagged {
        WAVES("Waves", 0),
        COSMOS("Cosmos", 1),
    }

    private val style by enumChoice("Style", HandStyle.COSMOS)
    private val speed by float("Speed", 1.0F, 0.0F..5.0F)
    private val scale by float("Scale", 1.0F, 0.25F..4.0F)
    private val fillOpacity by float("Opacity", 1.0F, 0.0F..1.0F)

    private val customColors by boolean("CustomColors", false)
    private val colorBg by color("Background", Color4b(0x0A, 0x0A, 0x12, 255))
    private val colorA by color("ColorLines", Color4b(0xD9, 0x33, 0x52, 255))
    private val colorB by color("ColorStars", Color4b(0xFF, 0x5C, 0x80, 255))

    private var uboBuffer: GpuBufferSlice? = null

    /** Writes the current params into the UBO. Called from `flipFrame` (no active render pass). */
    @JvmStatic
    fun updateHandUbo() {
        val slice = uboBuffer ?: ClientUniformDefine.HAND_CHAMS.createSingleBuffer().also { uboBuffer = it }
        val bg = colorBg
        val a = colorA
        val b = colorB
        slice.writeStd140 {
            putVec4(speed, scale, style.id.toFloat(), fillOpacity)
            putVec4(a.r / 255.0F, a.g / 255.0F, a.b / 255.0F, 0.0F)
            putVec4(b.r / 255.0F, b.g / 255.0F, b.b / 255.0F, 0.0F)
            putVec4(bg.r / 255.0F, bg.g / 255.0F, bg.b / 255.0F, if (customColors) 1.0F else 0.0F)
        }
    }

    @JvmStatic
    fun handUboSlice(): GpuBufferSlice? = uboBuffer

    private val PIPELINE: RenderPipeline =
        ClientRenderPipelines.newPipeline("hand_chams/item") {
            withSnippet(RenderPipelines.ENTITY_SNIPPET)
            withSnippet(RenderPipelines.GLOBALS_SNIPPET)
            withVertexShader(ClientShaders.Vertex.NebulaChams)
            withFragmentShader(ClientShaders.Fragment.HandChams)
            withUniform(ClientUniformDefine.HAND_CHAMS.uboName, UniformType.UNIFORM_BUFFER)
            withColorTargetState(ColorTargetState(BlendFunction.TRANSLUCENT))
            withCull(false)
        }

    private val ITEM_TYPE = Util.memoize<Identifier, RenderType> { texture ->
        RenderType.create(
            "hand_chams_item",
            RenderSetup.builder(PIPELINE).withTexture("Sampler0", texture).useLightmap().createRenderSetup()
        )
    }

    /** Render type for a first-person held item, keyed by its atlas texture. */
    @JvmStatic
    fun item(texture: Identifier): RenderType = ITEM_TYPE.apply(texture)

}
